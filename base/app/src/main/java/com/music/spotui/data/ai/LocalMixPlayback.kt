package com.music.spotui.data.ai

import android.content.Context
import com.music.spotui.data.GuestSession
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.SpotifyPlaylistDraft
import com.music.spotui.data.api.SpotifyPlaylistTransport
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.SessionActions
import com.music.spotui.extensions.ExtensionAudio
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified playback and playlist-saving helper for on-device mixes & Wrapped playlists.
 * Works across both Signed-In (Spotify / Downloads / Local files) and Guest (Local files / Extensions) modes.
 */
object LocalMixPlayback {

    internal data class SpotifyMixRequest(val songs: List<SongsModel>, val selected: SongsModel) {
        val contextUri: String get() = selected.url
        val order: List<String> get() = songs.map { it.url }
    }

    internal fun spotifyRequest(tracks: List<DailyMixTrack>, selectedIndex: Int): SpotifyMixRequest? {
        val picked = tracks.getOrNull(selectedIndex) ?: return null
        if (picked.spotifyTrackId.isBlank()) return null
        val songs = tracks.mapIndexedNotNull { index, track ->
            track.takeIf { it.spotifyTrackId.isNotBlank() }?.let { toSongsModel(it, index) }
        }
        return SpotifyMixRequest(songs, toSongsModel(picked, selectedIndex))
    }

    fun toSongsModel(track: DailyMixTrack, index: Int): SongsModel = SongsModel(
        id = track.key.hashCode().let { if (it == 0) index + 1 else it },
        title = track.title,
        album = track.album,
        singer = track.artist,
        coverUri = track.coverUri,
        url = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key,
        spotifyTrackId = track.spotifyTrackId,
    )

    /**
     * Exact row-identity matcher for Daily Mix list highlighting (REG-003).
     * Prefers volume-scoped media URIs when [currentMediaUri] is known so tracks on distinct
     * storage volumes with colliding MediaStore IDs never falsely highlight each other.
     */
    internal fun isTrackCurrent(
        track: DailyMixTrack,
        currentUri: String,
        currentMediaUri: String = "",
    ): Boolean {
        val trimmedUri = currentUri.trim()
        if (trimmedUri.isEmpty()) return false
        val normCurrentMedia = com.music.spotui.data.local.TrackIdentity.normalizeMediaUri(currentMediaUri)
        val normTrackMedia = com.music.spotui.data.local.TrackIdentity.normalizeMediaUri(track.mediaUri)
            .ifBlank { track.localTrack?.let(com.music.spotui.data.local.TrackIdentity::mediaUriOf).orEmpty() }
            .ifBlank {
                if (track.key.startsWith("local:uri:")) {
                    com.music.spotui.data.local.TrackIdentity.normalizeMediaUri(track.key.removePrefix("local:uri:"))
                } else ""
            }
        if (normCurrentMedia.isNotEmpty() && normTrackMedia.isNotEmpty()) {
            return normCurrentMedia == normTrackMedia
        }
        val songUrl = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key
        if (trimmedUri == songUrl || trimmedUri == track.key) return true
        if (track.spotifyTrackId.isNotBlank() && trimmedUri == "spotify:track:${track.spotifyTrackId}") return true
        if (track.localTrack != null && trimmedUri == "local:${track.localTrack.id}") return true
        if (track.mediaStoreId != null && trimmedUri == "local:${track.mediaStoreId}") return true
        if (track.key.startsWith("local:ms:") && trimmedUri == "local:${track.key.removePrefix("local:ms:")}") return true
        return false
    }

    /**
     * Plays [tracks] starting at [startIndex] (or shuffled) using [GeneratedPlaybackEngine].
     * Returns `true` if playback started cleanly.
     */
    suspend fun play(
        context: Context,
        mixTitle: String,
        tracks: List<DailyMixTrack>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        isGuest: Boolean = GuestSession.active,
    ): Boolean = GeneratedPlaybackEngine.play(
        context = context,
        mixTitle = mixTitle,
        tracks = tracks.map { it.toGeneratedItem() },
        startIndex = startIndex,
        shuffle = shuffle,
        isGuest = isGuest,
    ).started

    internal fun buildGuestQueue(
        tracks: List<DailyMixTrack>,
        resolved: List<LocalTrack?>,
        catalogueTrack: (DailyMixTrack, Int) -> LocalTrack = { track, index -> ExtensionAudio.localTrack(toSongsModel(track, index)) },
    ): List<LocalTrack>? {
        if (tracks.size != resolved.size) return null
        return tracks.mapIndexed { index, track ->
            resolved[index] ?: track.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                catalogueTrack(track, index)
            } ?: return null
        }.takeIf { it.isNotEmpty() }
    }

    data class SpotifySaveResult(val uri: String, val savedCount: Int, val omittedCount: Int)

    data class PlaylistDraftKey(
        val sessionGeneration: Long,
        val scope: String,
        val title: String,
        val orderedTrackIds: List<String>,
    )

    sealed interface SpotifySaveOutcome {
        data class Saved(val uri: String, val savedCount: Int, val omittedCount: Int) : SpotifySaveOutcome
        data object AlreadyInFlight : SpotifySaveOutcome
        data class RetryableFailure(val destinationUri: String, val cause: Throwable) : SpotifySaveOutcome
        data class NeedsUserReconciliation(val draftKey: PlaylistDraftKey, val title: String, val cause: Throwable) : SpotifySaveOutcome
        data object SessionChanged : SpotifySaveOutcome
        data object NoEligibleTracks : SpotifySaveOutcome
        data class PreconditionFailure(val cause: Throwable) : SpotifySaveOutcome
    }

    private val draftsByKey = ConcurrentHashMap<PlaylistDraftKey, SpotifyPlaylistDraft>()

    internal fun clearDraftsForTest() {
        draftsByKey.clear()
    }

    internal fun draftFor(
        scope: String,
        title: String,
        orderedTrackIds: List<String>,
        sessionGeneration: Long = SessionActions.generation,
        accountId: String? = ProfileCache.id?.trim()?.ifBlank { null },
        liveSessionGeneration: Long = SessionActions.generation,
        liveAccountId: String? = ProfileCache.id?.trim()?.ifBlank { null },
        draftFactory: (Long, String?) -> SpotifyPlaylistDraft = { gen, acc ->
            SpotifyPlaylistDraft(session = gen, accountId = acc)
        },
    ): Pair<PlaylistDraftKey, SpotifyPlaylistDraft> {
        val cleanLiveAcc = liveAccountId?.trim()?.ifBlank { null }
        // Evict drafts belonging to retired sessions or a different account, while preserving a
        // same-session draft across cold-start ProfileCache.id resolution (null -> accountId).
        draftsByKey.entries.removeIf { (k, d) ->
            k.sessionGeneration != liveSessionGeneration ||
                (d.ownerAccountId != null && cleanLiveAcc != null && d.ownerAccountId != cleanLiveAcc)
        }
        val key = PlaylistDraftKey(
            sessionGeneration = sessionGeneration,
            scope = scope,
            title = title.trim(),
            orderedTrackIds = orderedTrackIds,
        )
        val draft = draftsByKey.computeIfAbsent(key) {
            draftFactory(sessionGeneration, accountId?.trim()?.ifBlank { null })
        }
        return key to draft
    }

    /** Explicit user reconciliation after an unknown create outcome in the same session/account. */
    internal fun confirmAmbiguousCreateRetry(draftKey: PlaylistDraftKey): Boolean {
        val draft = draftsByKey[draftKey] ?: return false
        return draft.acknowledgeAmbiguousCreateAndAllowNew()
    }

    /** Explicit user reconciliation attaching an existing playlist URI to finish adding tracks. */
    internal fun attachReconciledPlaylist(draftKey: PlaylistDraftKey, uri: String): Boolean {
        val draft = draftsByKey[draftKey] ?: return false
        return draft.attachExistingDestination(uri)
    }

    /**
     * Saves [tracks] as a local device playlist in a single durable atomic write off the main thread
     * (available in both Signed-In and Guest modes). Returns the committed playlist ID ONLY after
     * verified disk persistence succeeds, or null on failure (never returning a phantom ID).
     */
    suspend fun saveAsLocalPlaylist(context: Context, name: String, tracks: List<DailyMixTrack>): String? =
        saveAsLocalPlaylistResult(context, name, tracks).getOrNull()

    /**
     * Durable result-returning variant of [saveAsLocalPlaylist] so callers can inspect commit
     * success vs failure directly.
     */
    suspend fun saveAsLocalPlaylistResult(context: Context, name: String, tracks: List<DailyMixTrack>): Result<String> =
        GeneratedPlaybackEngine.saveAsLocalPlaylistResult(context, name, tracks.map { it.toGeneratedItem() })

    /**
     * Saves ordered eligible Spotify track IDs using one reusable [SpotifyPlaylistDraft] per
     * `(sessionGeneration, scope, title, orderedTrackIds)` so retries reconcile the known
     * destination instead of creating orphan duplicate playlists (BUG-015).
     */
    internal suspend fun saveIdsToSpotify(
        scope: String,
        name: String,
        orderedIds: List<String>,
        totalSourceCount: Int = orderedIds.size,
        makePrivate: Boolean = true,
        isGuest: Boolean = GuestSession.active,
        sessionGeneration: Long = SessionActions.generation,
        accountId: String? = ProfileCache.id?.trim()?.ifBlank { null },
        transport: SpotifyPlaylistTransport = SpotifyPlaylistTransport.LIVE,
        currentSession: () -> Long = { SessionActions.generation },
        currentAccountId: () -> String? = { ProfileCache.id?.trim()?.ifBlank { null } },
    ): SpotifySaveOutcome {
        if (isGuest) return SpotifySaveOutcome.NoEligibleTracks
        val liveGen = currentSession()
        val liveAcc = currentAccountId()?.trim()?.ifBlank { null }
        val cleanBoundAcc = accountId?.trim()?.ifBlank { null }
        if (sessionGeneration != liveGen || (cleanBoundAcc != null && cleanBoundAcc != liveAcc)) {
            return SpotifySaveOutcome.SessionChanged
        }
        val eligible = orderedIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(50)
        if (eligible.isEmpty()) return SpotifySaveOutcome.NoEligibleTracks
        val omitted = (totalSourceCount - eligible.size).coerceAtLeast(0)
        val (draftKey, draft) = draftFor(
            scope = scope,
            title = name,
            orderedTrackIds = eligible,
            sessionGeneration = sessionGeneration,
            accountId = cleanBoundAcc ?: liveAcc,
            liveSessionGeneration = liveGen,
            liveAccountId = liveAcc,
            draftFactory = { gen, acc ->
                SpotifyPlaylistDraft(
                    session = gen,
                    accountId = acc,
                    currentSession = currentSession,
                    currentAccountId = currentAccountId,
                    transport = transport,
                )
            },
        )
        return when (val outcome = draft.saveDetailed(name, eligible, makePrivate = makePrivate)) {
            is SpotifyPlaylistDraft.SaveOutcome.Saved -> {
                draftsByKey.remove(draftKey, draft)
                SpotifySaveOutcome.Saved(uri = outcome.uri, savedCount = eligible.size, omittedCount = omitted)
            }
            SpotifyPlaylistDraft.SaveOutcome.AlreadyInFlight -> SpotifySaveOutcome.AlreadyInFlight
            is SpotifyPlaylistDraft.SaveOutcome.RetryableFailure ->
                SpotifySaveOutcome.RetryableFailure(outcome.destinationUri, outcome.cause)
            is SpotifyPlaylistDraft.SaveOutcome.AmbiguousCreateOutcome ->
                SpotifySaveOutcome.NeedsUserReconciliation(draftKey, name.trim(), outcome.cause)
            SpotifyPlaylistDraft.SaveOutcome.SessionChanged -> {
                draftsByKey.remove(draftKey, draft)
                SpotifySaveOutcome.SessionChanged
            }
            is SpotifyPlaylistDraft.SaveOutcome.PreconditionFailure ->
                SpotifySaveOutcome.PreconditionFailure(outcome.cause)
        }
    }

    /** Saves [tracks] as a private Spotify playlist (Signed-In mode only), returning full retry/reconciliation outcome. */
    suspend fun saveAsSpotifyPlaylistOutcome(
        scope: String,
        name: String,
        tracks: List<DailyMixTrack>,
        sessionGeneration: Long = SessionActions.generation,
        accountId: String? = ProfileCache.id?.trim()?.ifBlank { null },
    ): SpotifySaveOutcome = saveIdsToSpotify(
        scope = scope,
        name = name,
        orderedIds = spotifyTrackIdsForSave(tracks),
        totalSourceCount = tracks.size,
        makePrivate = true,
        sessionGeneration = sessionGeneration,
        accountId = accountId,
    )

    /** Saves [tracks] as a private Spotify playlist (Signed-In mode only), reporting omitted local/duplicate tracks. */
    suspend fun saveAsSpotifyPlaylistDetailed(name: String, tracks: List<DailyMixTrack>): SpotifySaveResult? =
        when (val outcome = saveAsSpotifyPlaylistOutcome(scope = "daily_mix", name = name, tracks = tracks)) {
            is SpotifySaveOutcome.Saved -> SpotifySaveResult(outcome.uri, outcome.savedCount, outcome.omittedCount)
            else -> null
        }

    internal fun spotifyTrackIdsForSave(tracks: List<DailyMixTrack>): List<String> =
        tracks.map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct()

    /** Saves [tracks] as a private Spotify playlist (Signed-In mode only). Returns playlist URI or null. */
    suspend fun saveAsSpotifyPlaylist(name: String, tracks: List<DailyMixTrack>): String? =
        saveAsSpotifyPlaylistDetailed(name, tracks)?.uri
}
