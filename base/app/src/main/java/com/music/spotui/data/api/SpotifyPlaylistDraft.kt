package com.music.spotui.data.api

import app.myspoti.api.PlaylistAccess
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.di.SessionActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Thrown by [SpotifyPlaylistDraft.save] when a prior create call had an unknown remote outcome. */
internal class AmbiguousPlaylistCreateException(cause: Throwable) :
    IllegalStateException("Playlist creation outcome is unknown; user reconciliation is required before creating another playlist", cause)

/** Minimal transport boundary for [SpotifyPlaylistDraft] so retries and failures are deterministically testable. */
internal interface SpotifyPlaylistTransport {
    fun isReady(): Boolean
    suspend fun create(name: String): String
    suspend fun setAccess(uri: String, access: PlaylistAccess)
    suspend fun listTrackUris(uri: String): Set<String>
    suspend fun addTracks(uri: String, trackUris: List<String>)
    fun onPlaylistCreated(uri: String) {}
    fun onPlaylistUpdated(uri: String) {}

    companion object {
        val LIVE: SpotifyPlaylistTransport = object : SpotifyPlaylistTransport {
            override fun isReady(): Boolean = MyspotiRuntime.api.ready.value

            override suspend fun create(name: String): String =
                MyspotiRuntime.api.playlists.create(name)

            override suspend fun setAccess(uri: String, access: PlaylistAccess) {
                MyspotiRuntime.api.playlists.setAccess(uri, access)
            }

            override suspend fun listTrackUris(uri: String): Set<String> {
                val playlists = MyspotiRuntime.api.playlists
                val collected = LinkedHashSet<String>()
                var offset = 0
                val pageSize = 100
                while (true) {
                    val page = playlists.tracks(uri, offset, pageSize)
                    page.items.forEach { collected.add(it.uri) }
                    val next = page.nextOffset ?: break
                    if (next <= offset) break
                    offset = next
                }
                return collected
            }

            override suspend fun addTracks(uri: String, trackUris: List<String>) {
                MyspotiRuntime.api.playlists.addTracks(uri, trackUris)
            }

            override fun onPlaylistCreated(uri: String) {
                Api.HomeCache.libraryRoot = null
                LibraryEdits.reloadSoon()
            }

            override fun onPlaylistUpdated(uri: String) {
                Api.HomeCache.invalidatePlaylist(uri.substringAfterLast(':'))
            }
        }
    }
}

/**
 * Keeps one Spotify playlist save draft per generation and ordered selection through retries (BUG-015):
 * - Serializes submits (`AlreadyInFlight`) so double taps cannot create duplicate playlists.
 * - Preserves a confirmed destination URI across privacy or add-track failures and reconciles its
 *   remote contents before adding only the missing tracks in order.
 * - Refuses to replay an ambiguous `create()` outcome (e.g. timeout or cancellation before create
 *   response) until the user explicitly reconciles via [attachExistingDestination] or
 *   [acknowledgeAmbiguousCreateAndAllowNew].
 * - Binds to both session generation and signed-in account owner so cross-account retries are blocked,
 *   while allowing a cold-start `null -> accountId` profile load within the SAME session generation.
 */
internal class SpotifyPlaylistDraft(
    private val session: Long = SessionActions.generation,
    accountId: String? = ProfileCache.id?.trim()?.ifBlank { null },
    private val currentSession: () -> Long = { SessionActions.generation },
    private val currentAccountId: () -> String? = { ProfileCache.id?.trim()?.ifBlank { null } },
    private val transport: SpotifyPlaylistTransport = SpotifyPlaylistTransport.LIVE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    sealed interface SaveOutcome {
        data class Saved(val uri: String, val addedCount: Int, val alreadyPresentCount: Int) : SaveOutcome
        data object AlreadyInFlight : SaveOutcome
        data class RetryableFailure(val destinationUri: String, val cause: Throwable) : SaveOutcome
        data class AmbiguousCreateOutcome(val cause: Throwable) : SaveOutcome
        data object SessionChanged : SaveOutcome
        data class PreconditionFailure(val cause: Throwable) : SaveOutcome
    }

    private val stateLock = Any()
    private val inFlight = AtomicBoolean(false)

    @Volatile private var boundAccountId: String? = accountId?.trim()?.ifBlank { null }
    @Volatile private var uri: String? = null
    @Volatile private var privateConfirmed: Boolean = false
    @Volatile private var pinnedOrderedIds: List<String>? = null
    @Volatile private var ambiguousCreateCause: Throwable? = null

    val destinationUri: String? get() = uri
    val ownerAccountId: String? get() = boundAccountId
    val isInFlight: Boolean get() = inFlight.get()
    val requiresUserReconciliation: Boolean get() = ambiguousCreateCause != null && uri == null

    /**
     * Explicit user reconciliation: attaches a playlist URI the user confirmed was created on Spotify
     * so the next save reconciles its tracks and adds only missing ones without creating another copy.
     */
    fun attachExistingDestination(existingUri: String): Boolean = synchronized(stateLock) {
        if (inFlight.get() || !isSessionValidLocked()) return@synchronized false
        val clean = existingUri.trim()
        if (clean.isEmpty()) return@synchronized false
        if (uri != clean) {
            privateConfirmed = false
        }
        uri = clean
        ambiguousCreateCause = null
        true
    }

    /**
     * Explicit user reconciliation: acknowledges an unknown create outcome after checking the library
     * and allows one new create attempt in the SAME session and account.
     */
    fun acknowledgeAmbiguousCreateAndAllowNew(): Boolean = synchronized(stateLock) {
        if (inFlight.get() || !isSessionValidLocked()) return@synchronized false
        if (uri != null) return@synchronized false
        ambiguousCreateCause = null
        true
    }

    /**
     * Attempts to create/reuse the draft's destination and reconcile the ordered track selection.
     * Never replays an ambiguous create automatically and never executes across a changed account/session.
     */
    suspend fun saveDetailed(
        name: String,
        ids: List<String>,
        makePrivate: Boolean = false,
    ): SaveOutcome {
        val cleanName = name.trim()
        val normalizedIds = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanName.isEmpty() || normalizedIds.isEmpty() || normalizedIds.size > 50) {
            return SaveOutcome.PreconditionFailure(
                IllegalArgumentException("Playlist save requires non-blank name and 1..50 unique track IDs"),
            )
        }
        if (!isSessionValid()) return SaveOutcome.SessionChanged
        if (!inFlight.compareAndSet(false, true)) return SaveOutcome.AlreadyInFlight

        return try {
            withContext(ioDispatcher) {
                if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged

                val priorAmbiguous = synchronized(stateLock) { ambiguousCreateCause }
                if (priorAmbiguous != null && uri == null) {
                    return@withContext SaveOutcome.AmbiguousCreateOutcome(priorAmbiguous)
                }

                if (!transport.isReady()) {
                    return@withContext SaveOutcome.PreconditionFailure(
                        IllegalStateException("Spotify playlist API is not ready"),
                    )
                }

                val targetIds = synchronized(stateLock) {
                    val existingOrder = pinnedOrderedIds
                    if (existingOrder != null) {
                        existingOrder
                    } else {
                        pinnedOrderedIds = normalizedIds
                        normalizedIds
                    }
                }

                val hadExistingUri = synchronized(stateLock) { uri }
                val destination = if (hadExistingUri != null) {
                    hadExistingUri
                } else {
                    if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged
                    val createdUri = try {
                        transport.create(cleanName)
                    } catch (ce: CancellationException) {
                        synchronized(stateLock) { ambiguousCreateCause = ce }
                        throw ce
                    } catch (e: Exception) {
                        synchronized(stateLock) { ambiguousCreateCause = e }
                        return@withContext SaveOutcome.AmbiguousCreateOutcome(e)
                    }
                    synchronized(stateLock) {
                        uri = createdUri
                        ambiguousCreateCause = null
                    }
                    if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged
                    runCatching { transport.onPlaylistCreated(createdUri) }
                    createdUri
                }

                if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged

                if (makePrivate && !privateConfirmed) {
                    try {
                        transport.setAccess(destination, PlaylistAccess.PRIVATE)
                        privateConfirmed = true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        return@withContext SaveOutcome.RetryableFailure(destination, e)
                    }
                }

                if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged

                // Always reconcile remote destination before adding whenever destination already existed
                // (or on any retry) so previously-added tracks are never duplicated.
                val existingUris = if (hadExistingUri == null) {
                    emptySet()
                } else {
                    try {
                        transport.listTrackUris(destination)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        return@withContext SaveOutcome.RetryableFailure(destination, e)
                    }
                }

                val desiredUris = targetIds.map { "spotify:track:$it" }
                val missing = desiredUris.filterNot(existingUris::contains)
                val alreadyPresent = desiredUris.size - missing.size

                if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged

                if (missing.isNotEmpty()) {
                    try {
                        transport.addTracks(destination, missing)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        return@withContext SaveOutcome.RetryableFailure(destination, e)
                    }
                }

                if (!isSessionValid()) return@withContext SaveOutcome.SessionChanged
                runCatching { transport.onPlaylistUpdated(destination) }
                SaveOutcome.Saved(
                    uri = destination,
                    addedCount = missing.size,
                    alreadyPresentCount = alreadyPresent,
                )
            }
        } finally {
            inFlight.set(false)
        }
    }

    /** Backwards-compatible throwing wrapper over [saveDetailed]. */
    suspend fun save(name: String, ids: List<String>, makePrivate: Boolean = false): String =
        when (val outcome = saveDetailed(name, ids, makePrivate)) {
            is SaveOutcome.Saved -> outcome.uri
            SaveOutcome.AlreadyInFlight -> throw IllegalStateException("Playlist save already in progress")
            SaveOutcome.SessionChanged -> throw IllegalStateException("Account or session changed during playlist save")
            is SaveOutcome.AmbiguousCreateOutcome -> throw AmbiguousPlaylistCreateException(outcome.cause)
            is SaveOutcome.RetryableFailure -> throw outcome.cause
            is SaveOutcome.PreconditionFailure -> throw outcome.cause
        }

    private fun isSessionValid(): Boolean = synchronized(stateLock) { isSessionValidLocked() }

    private fun isSessionValidLocked(): Boolean {
        if (session != currentSession()) return false
        val currentAcc = currentAccountId()?.trim()?.ifBlank { null }
        val bound = boundAccountId
        if (bound != null && bound != currentAcc) return false
        // Cold-start ProfileCache.id resolution within the SAME sessionGeneration binds cleanly
        // without discarding the in-progress draft or allowing cross-account reuse.
        if (bound == null && currentAcc != null) {
            boundAccountId = currentAcc
        }
        return true
    }
}
