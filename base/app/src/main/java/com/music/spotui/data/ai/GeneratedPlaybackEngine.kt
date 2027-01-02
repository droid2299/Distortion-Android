package com.music.spotui.data.ai

import android.content.Context
import com.music.spotui.data.DataSaver
import com.music.spotui.data.GuestSession
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Canonical generated-set track model shared across Daily Mixes, Vibe Flow (Energy Curve & Match Vibe),
 * Moods (All & filtered), and AI DJ (presets & custom prompts).
 */
data class GeneratedTrackItem(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUri: String,
    val spotifyTrackId: String = "",
    val localTrack: LocalTrack? = null,
    val mediaUri: String = "",
    val mediaStoreId: Long? = null,
) {
    fun toSongsModel(index: Int): SongsModel = SongsModel(
        id = key.hashCode().let { if (it == 0) index + 1 else it },
        title = title,
        album = album,
        singer = artist,
        coverUri = coverUri,
        url = if (spotifyTrackId.isNotBlank()) "spotify:track:$spotifyTrackId" else key,
        spotifyTrackId = spotifyTrackId,
    )
}

fun DailyMixTrack.toGeneratedItem(): GeneratedTrackItem = GeneratedTrackItem(
    key = key,
    title = title,
    artist = artist,
    album = album,
    coverUri = coverUri,
    spotifyTrackId = spotifyTrackId,
    localTrack = localTrack,
    mediaUri = mediaUri,
    mediaStoreId = mediaStoreId,
)

fun VibeTrack.toGeneratedItem(): GeneratedTrackItem = GeneratedTrackItem(
    key = key,
    title = title,
    artist = artist,
    album = album,
    coverUri = coverUri,
    spotifyTrackId = spotifyTrackId,
    localTrack = localTrack,
    mediaUri = localTrack?.let(TrackIdentity::mediaUriOf).orEmpty(),
    mediaStoreId = localTrack?.let(TrackIdentity::mediaStoreIdOf),
)

fun TaggedTrack.toGeneratedItem(): GeneratedTrackItem = GeneratedTrackItem(
    key = key,
    title = title,
    artist = artist,
    album = album.ifBlank { moods.joinToString(" · ") { it.label } },
    coverUri = coverUri,
    spotifyTrackId = spotifyTrackId,
    localTrack = localTrack,
    mediaUri = localTrack?.let(TrackIdentity::mediaUriOf).orEmpty(),
    mediaStoreId = localTrack?.let(TrackIdentity::mediaStoreIdOf),
)

fun DjCandidate.toGeneratedItem(): GeneratedTrackItem = GeneratedTrackItem(
    key = key,
    title = title,
    artist = artist,
    album = album,
    coverUri = coverUri,
    spotifyTrackId = spotifyTrackId,
    localTrack = localTrack,
    mediaUri = mediaUri,
    mediaStoreId = mediaStoreId,
)

enum class UnavailableReason {
    EMPTY,
    SELECTION_UNAVAILABLE,
    DATA_SAVER_BLOCKED,
}

sealed interface MixedQueueEntry {
    val item: GeneratedTrackItem

    data class Local(override val item: GeneratedTrackItem, val track: LocalTrack) : MixedQueueEntry
    data class Spotify(override val item: GeneratedTrackItem, val song: SongsModel) : MixedQueueEntry
}

/**
 * Pure, deterministic playback plan produced by [GeneratedPlaybackEngine.plan].
 * Never emits synthetic `distortion:*` Spotify context URIs.
 */
sealed interface GeneratedPlaybackPlan {
    data class SpotifyQueue(
        val contextUri: String,
        val selected: SongsModel,
        val songs: List<SongsModel>,
        val order: List<String>,
        val selectedOrderIndex: Int,
        val mixTitle: String,
        val sessionRevision: String,
    ) : GeneratedPlaybackPlan {
        init {
            require(contextUri.startsWith("spotify:track:")) {
                "Generated Spotify contextUri must be a real playable track URI, got: $contextUri"
            }
            require(order.isNotEmpty() && selected.url in order) {
                "Generated Spotify order must contain selected track ${selected.url}"
            }
        }
    }

    data class LocalQueue(
        val tracks: List<LocalTrack>,
        val startIndex: Int,
        val mixTitle: String,
        val sessionRevision: String,
        val unavailableKeys: List<String> = emptyList(),
    ) : GeneratedPlaybackPlan

    data class MixedQueue(
        val entries: List<MixedQueueEntry>,
        val startIndex: Int,
        val mixTitle: String,
        val sessionRevision: String,
        val unavailableKeys: List<String> = emptyList(),
    ) : GeneratedPlaybackPlan {
        fun entryAt(index: Int): MixedQueueEntry? = entries.getOrNull(index)
        fun nextIndex(from: Int): Int? = (from + 1).takeIf { it in entries.indices }
        fun previousIndex(from: Int): Int? = (from - 1).takeIf { it in entries.indices }
    }

    data class Unavailable(val reason: UnavailableReason) : GeneratedPlaybackPlan
}

/**
 * Observable terminal result for generated playback startup (BUG-041).
 */
sealed interface PlaybackStartResult {
    val started: Boolean get() = this is Started

    data class Started(val sessionRevision: String, val engine: String) : PlaybackStartResult
    data object BlockedDataSaver : PlaybackStartResult
    data class Unavailable(val reason: UnavailableReason) : PlaybackStartResult
    data object Cancelled : PlaybackStartResult
    data class TimedOut(val engine: String) : PlaybackStartResult
    data class Failed(val message: String) : PlaybackStartResult
}

/**
 * Revision-safe session tracker so a newly generated set with the same title but different track
 * order offers Play instead of controlling an older session (BUG-013).
 */
object GeneratedSessionTracker {
    private val _activeRevision = MutableStateFlow<String?>(null)
    val activeRevisionState: StateFlow<String?> = _activeRevision

    val activeRevision: String?
        get() = _activeRevision.value

    @Volatile
    var activeTitle: String? = null
        private set

    @Volatile
    var activeMixedPlan: GeneratedPlaybackPlan.MixedQueue? = null
        private set

    @Volatile
    var activeMixedIndex: Int = -1
        private set

    @Volatile
    var activeMixedRunEnd: Int = -1
        private set

    fun computeRevision(mixTitle: String, keys: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(mixTitle.toByteArray(Charsets.UTF_8))
        digest.update(0)
        for (k in keys) {
            digest.update(k.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    fun markStarted(
        mixTitle: String,
        revision: String,
        mixedPlan: GeneratedPlaybackPlan.MixedQueue? = null,
        mixedIndex: Int = -1,
        mixedRunEnd: Int = mixedIndex,
    ) {
        activeTitle = mixTitle
        _activeRevision.value = revision
        activeMixedPlan = mixedPlan
        activeMixedIndex = mixedIndex
        activeMixedRunEnd = mixedRunEnd
    }

    fun updateMixedCursor(index: Int, runEnd: Int = index) {
        activeMixedIndex = index
        activeMixedRunEnd = runEnd
    }

    fun clear() {
        activeTitle = null
        _activeRevision.value = null
        activeMixedPlan = null
        activeMixedIndex = -1
        activeMixedRunEnd = -1
    }

    /**
     * Returns true ONLY when the active playback session matches this exact [mixTitle] and
     * [orderedKeys] revision, preventing same-title mixes with different orders from hijacking controls.
     */
    fun isRevisionActive(
        mixTitle: String,
        orderedKeys: List<String>,
        isLocalActive: Boolean,
        localContextName: String,
        nowPlayingContextUri: String,
        nowPlayingContextName: String,
        knownContextName: (String) -> String,
    ): Boolean {
        val expected = computeRevision(mixTitle, orderedKeys)
        val tracked = activeRevision
        if (tracked != null && tracked != expected) return false
        val engineMatches = if (isLocalActive) {
            localContextName == mixTitle
        } else {
            nowPlayingContextName == mixTitle || knownContextName(nowPlayingContextUri) == mixTitle
        }
        return engineMatches && (tracked == null || tracked == expected)
    }
}

/**
 * Pluggable transport seam for generated playback dispatch and startup confirmation (REG-003).
 * Production code uses [LIVE]; unit tests can inject a recording transport to assert exact context,
 * order, rapid-tap superseding, and zero late starts from disposed screens without live players.
 */
internal interface GeneratedPlaybackTransport {
    fun playLocal(tracks: List<LocalTrack>, startIndex: Int, mixTitle: String)
    fun isLocalConfirmed(mixTitle: String): Boolean
    fun playSpotify(
        context: Context?,
        selectedUrl: String,
        contextUri: String,
        order: List<String>,
        songs: List<SongsModel>,
        mixTitle: String,
    )
    fun isSpotifyConfirmed(selectedUrl: String, mixTitle: String): Boolean

    companion object {
        val LIVE: GeneratedPlaybackTransport = object : GeneratedPlaybackTransport {
            override fun playLocal(tracks: List<LocalTrack>, startIndex: Int, mixTitle: String) {
                LocalPlayer.play(tracks, startIndex, shuffle = false, context = mixTitle)
            }

            override fun isLocalConfirmed(mixTitle: String): Boolean =
                LocalPlayer.active.value && LocalPlayer.contextName == mixTitle

            override fun playSpotify(
                context: Context?,
                selectedUrl: String,
                contextUri: String,
                order: List<String>,
                songs: List<SongsModel>,
                mixTitle: String,
            ) {
                SongPlayer.registerContextName(contextUri, mixTitle)
                SongPlayer.playSong(
                    song = selectedUrl,
                    context = context,
                    contextUri = contextUri,
                    order = order,
                    songs = songs,
                )
            }

            override fun isSpotifyConfirmed(selectedUrl: String, mixTitle: String): Boolean {
                val np = SongPlayer.nowPlaying.value
                return np.uri == selectedUrl ||
                    (Graph.currentSongState.playingState.value &&
                        (np.contextName == mixTitle || SongPlayer.knownContextName(np.contextUri) == mixTitle))
            }
        }
    }
}

/**
 * Single unified playback and local-playlist save engine for all generated on-device sets:
 * Daily Mixes, Vibe Flow (Energy Curve & Match Vibe), Moods, and AI DJ.
 */
object GeneratedPlaybackEngine {
    private val dispatchSeq = AtomicLong(0L)
    private val dispatchingDepth = AtomicInteger(0)
    private val mixedScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun isDispatchingGenerated(): Boolean = dispatchingDepth.get() > 0

    private inline fun <T> withGeneratedDispatch(block: () -> T): T {
        dispatchingDepth.incrementAndGet()
        return try {
            block()
        } finally {
            dispatchingDepth.decrementAndGet()
        }
    }

    /** Pure helper: returns the inclusive end index of the contiguous same-engine run starting at [index]. */
    internal fun contiguousRunEnd(plan: GeneratedPlaybackPlan.MixedQueue, index: Int): Int {
        val first = plan.entryAt(index) ?: return index
        val isLocal = first is MixedQueueEntry.Local
        var end = index
        while (end + 1 < plan.entries.size) {
            val nextIsLocal = plan.entries[end + 1] is MixedQueueEntry.Local
            if (nextIsLocal != isLocal) break
            end++
        }
        return end
    }

    /**
     * Pure testable mixed-queue step logic: given the active [plan] and [currentIndex],
     * computes the next/previous target index (`delta = +1` or `-1`) and invokes [onDispatch]
     * with the target entry and contiguous run end. Returns `false` if at queue boundary.
     */
    internal fun stepMixedQueue(
        plan: GeneratedPlaybackPlan.MixedQueue,
        currentIndex: Int,
        delta: Int,
        onDispatch: (targetIndex: Int, entry: MixedQueueEntry, runEnd: Int) -> Unit,
    ): Boolean {
        val target = when {
            delta > 0 -> plan.nextIndex(currentIndex)
            delta < 0 -> plan.previousIndex(currentIndex)
            else -> currentIndex.takeIf { it in plan.entries.indices }
        } ?: return false
        val entry = plan.entryAt(target) ?: return false
        val runEnd = contiguousRunEnd(plan, target)
        onDispatch(target, entry, runEnd)
        return true
    }

    /**
     * Runtime hook called by [SongPlayer.next]/[SongPlayer.previous] and [LocalPlayer.next]/[LocalPlayer.previous]
     * to traverse across Local <-> Spotify boundaries in exact mixed-set order (BUG-010).
     */
    fun tryHandleMixedStep(context: Context, delta: Int): Boolean {
        val plan = GeneratedSessionTracker.activeMixedPlan ?: return false
        val currentIdx = GeneratedSessionTracker.activeMixedIndex
        if (currentIdx !in plan.entries.indices) return false
        val target = if (delta > 0) plan.nextIndex(currentIdx) else plan.previousIndex(currentIdx)
        if (target == null) return false
        mixedScope.launch {
            dispatchMixedEntry(context, plan, target)
        }
        return true
    }

    /**
     * Runtime hook called by [LocalPlayer] when a contiguous local run reaches [Player.STATE_ENDED]:
     * seamlessly hands off to the next Spotify entry in the active [GeneratedPlaybackPlan.MixedQueue].
     */
    fun onLocalQueueEnded(context: Context): Boolean {
        val plan = GeneratedSessionTracker.activeMixedPlan ?: return false
        val runEnd = GeneratedSessionTracker.activeMixedRunEnd
        val nextIdx = plan.nextIndex(runEnd) ?: return false
        mixedScope.launch {
            dispatchMixedEntry(context, plan, nextIdx)
        }
        return true
    }

    private const val PLAYBACK_START_TIMEOUT_MS = 8_000L
    private const val PLAYBACK_POLL_MS = 50L

    /**
     * Pure testable bounded startup acknowledgement observer (BUG-041).
     * Resolves to [PlaybackStartResult.Started], [PlaybackStartResult.Cancelled],
     * [PlaybackStartResult.TimedOut], or [PlaybackStartResult.Failed] within [timeoutMs].
     */
    internal suspend fun awaitStartupAck(
        sessionRevision: String,
        engine: String,
        isCurrent: () -> Boolean,
        isConfirmed: () -> Boolean,
        failureMessage: () -> String? = { null },
        timeoutMs: Long = PLAYBACK_START_TIMEOUT_MS,
        pollIntervalMs: Long = PLAYBACK_POLL_MS,
    ): PlaybackStartResult {
        var elapsed = 0L
        while (true) {
            if (!isCurrent()) return PlaybackStartResult.Cancelled
            failureMessage()?.let { return PlaybackStartResult.Failed(it) }
            if (isConfirmed()) return PlaybackStartResult.Started(sessionRevision, engine)
            if (elapsed >= timeoutMs) return PlaybackStartResult.TimedOut(engine)
            val step = pollIntervalMs.coerceAtMost(timeoutMs - elapsed).coerceAtLeast(1L)
            delay(step)
            elapsed += step
        }
    }

    /** Pure planning function — zero Android/player side effects; fully unit-testable. */
    fun plan(
        mixTitle: String,
        tracks: List<GeneratedTrackItem>,
        selectedIndex: Int,
        resolvedLocals: List<LocalTrack?>,
        isGuest: Boolean,
        dataSaverActive: Boolean = false,
        canonicalRevisionKeys: List<String> = tracks.map { it.key },
        catalogueTrack: (GeneratedTrackItem, Int) -> LocalTrack = { item, index ->
            ExtensionAudio.localTrack(item.toSongsModel(index))
        },
    ): GeneratedPlaybackPlan {
        if (tracks.isEmpty() || tracks.size != resolvedLocals.size) {
            return GeneratedPlaybackPlan.Unavailable(UnavailableReason.EMPTY)
        }
        if (selectedIndex !in tracks.indices) {
            return GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE)
        }

        val revision = GeneratedSessionTracker.computeRevision(mixTitle, canonicalRevisionKeys)
        val picked = tracks[selectedIndex]
        val pickedLocal = resolvedLocals[selectedIndex]?.takeIf { it.uri.scheme != ExtensionAudio.SCHEME }

        if (isGuest) {
            // BUG-009: Selected track must itself be playable (local file or Spotify ID via extension).
            val pickedResolvable = pickedLocal != null || picked.spotifyTrackId.isNotBlank()
            if (!pickedResolvable) {
                return GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE)
            }
            if (pickedLocal == null && dataSaverActive) {
                return GeneratedPlaybackPlan.Unavailable(UnavailableReason.DATA_SAVER_BLOCKED)
            }
            // BUG-011: Keep all resolvable rows in exact order instead of aborting on one missing sibling.
            val queue = ArrayList<LocalTrack>(tracks.size)
            val unavailable = ArrayList<String>()
            var mappedStart = -1
            tracks.forEachIndexed { idx, item ->
                val local = resolvedLocals[idx]?.takeIf { it.uri.scheme != ExtensionAudio.SCHEME }
                val playable = local ?: item.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                    if (dataSaverActive) null else catalogueTrack(item, idx)
                }
                if (playable != null) {
                    if (idx == selectedIndex) mappedStart = queue.size
                    queue += playable
                } else {
                    unavailable += item.key
                }
            }
            if (queue.isEmpty() || mappedStart !in queue.indices) {
                return GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE)
            }
            return GeneratedPlaybackPlan.LocalQueue(
                tracks = queue,
                startIndex = mappedStart,
                mixTitle = mixTitle,
                sessionRevision = revision,
                unavailableKeys = unavailable,
            )
        }

        // Signed-In mode: classify each row as local/offline vs Spotify.
        val pickedHasLocal = pickedLocal != null
        val pickedHasSpotify = picked.spotifyTrackId.isNotBlank()
        if (!pickedHasLocal && !pickedHasSpotify) {
            // BUG-009: Never fall through to an unrelated local track at index 0.
            return GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE)
        }
        if (!pickedHasLocal && dataSaverActive) {
            return GeneratedPlaybackPlan.Unavailable(UnavailableReason.DATA_SAVER_BLOCKED)
        }

        val mixedEntries = ArrayList<MixedQueueEntry>(tracks.size)
        val unavailable = ArrayList<String>()
        var mappedStart = -1
        var hasLocalEntries = false
        var hasSpotifyEntries = false

        tracks.forEachIndexed { idx, item ->
            val local = resolvedLocals[idx]?.takeIf { it.uri.scheme != ExtensionAudio.SCHEME }
            val entry: MixedQueueEntry? = when {
                local != null -> {
                    hasLocalEntries = true
                    MixedQueueEntry.Local(item, local)
                }
                item.spotifyTrackId.isNotBlank() && !dataSaverActive -> {
                    hasSpotifyEntries = true
                    MixedQueueEntry.Spotify(item, item.toSongsModel(idx))
                }
                else -> null
            }
            if (entry != null) {
                if (idx == selectedIndex) mappedStart = mixedEntries.size
                mixedEntries += entry
            } else {
                unavailable += item.key
            }
        }

        if (mixedEntries.isEmpty() || mappedStart !in mixedEntries.indices) {
            return GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE)
        }

        // Pure local/offline queue
        if (hasLocalEntries && !hasSpotifyEntries) {
            return GeneratedPlaybackPlan.LocalQueue(
                tracks = mixedEntries.map { (it as MixedQueueEntry.Local).track },
                startIndex = mappedStart,
                mixTitle = mixTitle,
                sessionRevision = revision,
                unavailableKeys = unavailable,
            )
        }

        // Pure Spotify queue (ARCH-001, BUG-007, BUG-008): real track contextUri + explicit order.
        if (hasSpotifyEntries && !hasLocalEntries) {
            val songs = mixedEntries.map { (it as MixedQueueEntry.Spotify).song }
            val selectedSong = songs[mappedStart]
            return GeneratedPlaybackPlan.SpotifyQueue(
                contextUri = selectedSong.url,
                selected = selectedSong,
                songs = songs,
                order = songs.map { it.url },
                selectedOrderIndex = mappedStart,
                mixTitle = mixTitle,
                sessionRevision = revision,
            )
        }

        // BUG-010: Cross-source set (Spotify + Downloads/Local) — preserve all playable entries in exact order.
        return GeneratedPlaybackPlan.MixedQueue(
            entries = mixedEntries,
            startIndex = mappedStart,
            mixTitle = mixTitle,
            sessionRevision = revision,
            unavailableKeys = unavailable,
        )
    }

    /**
     * Plays a generated set across Signed-In and Guest modes and returns an explicit
     * [PlaybackStartResult] instead of silently swallowing errors.
     */
    suspend fun play(
        context: Context,
        mixTitle: String,
        tracks: List<GeneratedTrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        isGuest: Boolean = GuestSession.active,
        dataSaverActive: Boolean = DataSaver.active,
        isScreenActive: () -> Boolean = { true },
    ): PlaybackStartResult = playWithTransport(
        context = context,
        mixTitle = mixTitle,
        tracks = tracks,
        startIndex = startIndex,
        shuffle = shuffle,
        isGuest = isGuest,
        dataSaverActive = dataSaverActive,
        isScreenActive = isScreenActive,
        resolveTracks = { ordered ->
            val resolutionCtx = resolveIdentityContext(context, isGuest = isGuest)
            withContext(Dispatchers.IO) { ordered.map { resolveLocalTrack(it, resolutionCtx) } }
        },
        transport = GeneratedPlaybackTransport.LIVE,
    )

    internal suspend fun playWithTransport(
        context: Context?,
        mixTitle: String,
        tracks: List<GeneratedTrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        isGuest: Boolean = GuestSession.active,
        dataSaverActive: Boolean = DataSaver.active,
        isScreenActive: () -> Boolean = { true },
        resolveTracks: suspend (List<GeneratedTrackItem>) -> List<LocalTrack?>,
        transport: GeneratedPlaybackTransport,
        catalogueTrack: (GeneratedTrackItem, Int) -> LocalTrack = { item, index ->
            ExtensionAudio.localTrack(item.toSongsModel(index))
        },
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
        ackTimeoutMs: Long = PLAYBACK_START_TIMEOUT_MS,
        ackPollIntervalMs: Long = PLAYBACK_POLL_MS,
    ): PlaybackStartResult {
        if (tracks.isEmpty()) return PlaybackStartResult.Unavailable(UnavailableReason.EMPTY)
        if (!isScreenActive()) return PlaybackStartResult.Cancelled
        val token = dispatchSeq.incrementAndGet()
        val canonicalKeys = tracks.map { it.key }
        val ordered = if (shuffle && tracks.size > 1) tracks.shuffled() else tracks
        val safeIndex = startIndex.coerceIn(ordered.indices)

        return try {
            val resolved = resolveTracks(ordered)
            currentCoroutineContext().ensureActive()
            if (dispatchSeq.get() != token || !isScreenActive()) {
                dispatchSeq.compareAndSet(token, token + 1)
                return PlaybackStartResult.Cancelled
            }

            val plan = plan(
                mixTitle = mixTitle,
                tracks = ordered,
                selectedIndex = safeIndex,
                resolvedLocals = resolved,
                isGuest = isGuest,
                dataSaverActive = dataSaverActive,
                canonicalRevisionKeys = canonicalKeys,
                catalogueTrack = catalogueTrack,
            )

            dispatchPlan(
                context = context,
                plan = plan,
                token = token,
                isScreenActive = isScreenActive,
                transport = transport,
                mainDispatcher = mainDispatcher,
                ackTimeoutMs = ackTimeoutMs,
                ackPollIntervalMs = ackPollIntervalMs,
            )
        } catch (ce: CancellationException) {
            dispatchSeq.compareAndSet(token, token + 1)
            throw ce
        }
    }

    private suspend fun dispatchPlan(
        context: Context?,
        plan: GeneratedPlaybackPlan,
        token: Long,
        isScreenActive: () -> Boolean = { true },
        transport: GeneratedPlaybackTransport = GeneratedPlaybackTransport.LIVE,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
        ackTimeoutMs: Long = PLAYBACK_START_TIMEOUT_MS,
        ackPollIntervalMs: Long = PLAYBACK_POLL_MS,
    ): PlaybackStartResult {
        currentCoroutineContext().ensureActive()
        if (dispatchSeq.get() != token || !isScreenActive()) {
            dispatchSeq.compareAndSet(token, token + 1)
            return PlaybackStartResult.Cancelled
        }
        return when (plan) {
            is GeneratedPlaybackPlan.Unavailable -> {
                if (plan.reason == UnavailableReason.DATA_SAVER_BLOCKED) {
                    PlaybackStartResult.BlockedDataSaver
                } else {
                    PlaybackStartResult.Unavailable(plan.reason)
                }
            }

            is GeneratedPlaybackPlan.LocalQueue -> {
                var cancelledBeforeStart = false
                val launchError = withContext(mainDispatcher) {
                    currentCoroutineContext().ensureActive()
                    if (dispatchSeq.get() != token || !isScreenActive()) {
                        cancelledBeforeStart = true
                        return@withContext null
                    }
                    try {
                        GeneratedSessionTracker.markStarted(plan.mixTitle, plan.sessionRevision)
                        withGeneratedDispatch {
                            transport.playLocal(plan.tracks, plan.startIndex, plan.mixTitle)
                        }
                        null
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        t.message ?: t.javaClass.simpleName
                    }
                }
                if (cancelledBeforeStart) {
                    dispatchSeq.compareAndSet(token, token + 1)
                    return PlaybackStartResult.Cancelled
                }
                if (launchError != null) return PlaybackStartResult.Failed(launchError)
                awaitStartupAck(
                    sessionRevision = plan.sessionRevision,
                    engine = "local",
                    isCurrent = { dispatchSeq.get() == token && isScreenActive() },
                    isConfirmed = { transport.isLocalConfirmed(plan.mixTitle) },
                    timeoutMs = ackTimeoutMs,
                    pollIntervalMs = ackPollIntervalMs,
                )
            }

            is GeneratedPlaybackPlan.SpotifyQueue -> {
                var cancelledBeforeStart = false
                val launchError = withContext(mainDispatcher) {
                    currentCoroutineContext().ensureActive()
                    if (dispatchSeq.get() != token || !isScreenActive()) {
                        cancelledBeforeStart = true
                        return@withContext null
                    }
                    try {
                        GeneratedSessionTracker.markStarted(plan.mixTitle, plan.sessionRevision)
                        withGeneratedDispatch {
                            transport.playSpotify(
                                context = context,
                                selectedUrl = plan.selected.url,
                                contextUri = plan.contextUri,
                                order = plan.order,
                                songs = plan.songs,
                                mixTitle = plan.mixTitle,
                            )
                        }
                        null
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        t.message ?: t.javaClass.simpleName
                    }
                }
                if (cancelledBeforeStart) {
                    dispatchSeq.compareAndSet(token, token + 1)
                    return PlaybackStartResult.Cancelled
                }
                if (launchError != null) return PlaybackStartResult.Failed(launchError)
                awaitStartupAck(
                    sessionRevision = plan.sessionRevision,
                    engine = "spotify",
                    isCurrent = { dispatchSeq.get() == token && isScreenActive() },
                    isConfirmed = { transport.isSpotifyConfirmed(plan.selected.url, plan.mixTitle) },
                    timeoutMs = ackTimeoutMs,
                    pollIntervalMs = ackPollIntervalMs,
                )
            }

            is GeneratedPlaybackPlan.MixedQueue -> {
                dispatchMixedEntry(
                    context = context,
                    plan = plan,
                    index = plan.startIndex,
                    token = token,
                    isScreenActive = isScreenActive,
                    transport = transport,
                    mainDispatcher = mainDispatcher,
                    ackTimeoutMs = ackTimeoutMs,
                    ackPollIntervalMs = ackPollIntervalMs,
                )
            }
        }
    }

    /**
     * Starts a [GeneratedPlaybackPlan.MixedQueue] at [index], preserving the full ordered set in
     * [GeneratedSessionTracker] and dispatching only the contiguous same-engine run starting at [index]
     * so track transitions and Next/Previous traverse every Local <-> Spotify boundary in exact order.
     */
    internal suspend fun dispatchMixedEntry(
        context: Context?,
        plan: GeneratedPlaybackPlan.MixedQueue,
        index: Int,
        token: Long = dispatchSeq.incrementAndGet(),
        isScreenActive: () -> Boolean = { true },
        transport: GeneratedPlaybackTransport = GeneratedPlaybackTransport.LIVE,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
        ackTimeoutMs: Long = PLAYBACK_START_TIMEOUT_MS,
        ackPollIntervalMs: Long = PLAYBACK_POLL_MS,
    ): PlaybackStartResult {
        currentCoroutineContext().ensureActive()
        if (dispatchSeq.get() != token || !isScreenActive()) {
            dispatchSeq.compareAndSet(token, token + 1)
            return PlaybackStartResult.Cancelled
        }
        val entry = plan.entryAt(index)
            ?: return PlaybackStartResult.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE)
        val runEnd = contiguousRunEnd(plan, index)
        return when (entry) {
            is MixedQueueEntry.Local -> {
                val contiguousLocals = (index..runEnd).map { (plan.entries[it] as MixedQueueEntry.Local).track }
                var cancelledBeforeStart = false
                val launchError = withContext(mainDispatcher) {
                    currentCoroutineContext().ensureActive()
                    if (dispatchSeq.get() != token || !isScreenActive()) {
                        cancelledBeforeStart = true
                        return@withContext null
                    }
                    try {
                        GeneratedSessionTracker.markStarted(plan.mixTitle, plan.sessionRevision, plan, index, runEnd)
                        withGeneratedDispatch {
                            transport.playLocal(contiguousLocals, 0, plan.mixTitle)
                        }
                        null
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        t.message ?: t.javaClass.simpleName
                    }
                }
                if (cancelledBeforeStart) {
                    dispatchSeq.compareAndSet(token, token + 1)
                    return PlaybackStartResult.Cancelled
                }
                if (launchError != null) return PlaybackStartResult.Failed(launchError)
                awaitStartupAck(
                    sessionRevision = plan.sessionRevision,
                    engine = "mixed-local",
                    isCurrent = { dispatchSeq.get() == token && isScreenActive() },
                    isConfirmed = { transport.isLocalConfirmed(plan.mixTitle) },
                    timeoutMs = ackTimeoutMs,
                    pollIntervalMs = ackPollIntervalMs,
                )
            }

            is MixedQueueEntry.Spotify -> {
                val contiguousSongs = (index..runEnd).map { (plan.entries[it] as MixedQueueEntry.Spotify).song }
                val order = contiguousSongs.map { it.url }
                var cancelledBeforeStart = false
                val launchError = withContext(mainDispatcher) {
                    currentCoroutineContext().ensureActive()
                    if (dispatchSeq.get() != token || !isScreenActive()) {
                        cancelledBeforeStart = true
                        return@withContext null
                    }
                    try {
                        GeneratedSessionTracker.markStarted(plan.mixTitle, plan.sessionRevision, plan, index, runEnd)
                        withGeneratedDispatch {
                            transport.playSpotify(
                                context = context,
                                selectedUrl = entry.song.url,
                                contextUri = entry.song.url,
                                order = order,
                                songs = contiguousSongs,
                                mixTitle = plan.mixTitle,
                            )
                        }
                        null
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        t.message ?: t.javaClass.simpleName
                    }
                }
                if (cancelledBeforeStart) {
                    dispatchSeq.compareAndSet(token, token + 1)
                    return PlaybackStartResult.Cancelled
                }
                if (launchError != null) return PlaybackStartResult.Failed(launchError)
                awaitStartupAck(
                    sessionRevision = plan.sessionRevision,
                    engine = "mixed-spotify",
                    isCurrent = { dispatchSeq.get() == token && isScreenActive() },
                    isConfirmed = { transport.isSpotifyConfirmed(entry.song.url, plan.mixTitle) },
                    timeoutMs = ackTimeoutMs,
                    pollIntervalMs = ackPollIntervalMs,
                )
            }
        }
    }

    /** Durable atomic save of any generated set into a local device playlist. */
    suspend fun saveAsLocalPlaylistResult(
        context: Context,
        name: String,
        tracks: List<GeneratedTrackItem>,
    ): Result<String> {
        val resolutionCtx = resolveIdentityContext(context, isGuest = GuestSession.active)
        val localTracks = withContext(Dispatchers.IO) {
            tracks.mapIndexedNotNull { idx, item ->
                resolveLocalTrack(item, resolutionCtx) ?: item.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                    ExtensionAudio.localTrack(item.toSongsModel(idx))
                }
            }
        }
        if (localTracks.isEmpty()) {
            return Result.failure(IllegalStateException("No saveable tracks in generated set"))
        }
        LocalPlaylists.init(context)
        return LocalPlaylists.createWithItems(name, localTracks).map { it.id }
    }

    internal suspend fun resolveIdentityContext(
        context: Context,
        isGuest: Boolean = GuestSession.active,
    ): TrackIdentity.ResolutionContext = withContext(Dispatchers.IO) {
        val hasPerm = LocalMusic.hasPermission(context)
        LocalPlaylists.init(context)
        val locals = buildList {
            if (hasPerm) {
                runCatching { addAll(LocalMusic.tracks(context)) }
            }
            if (isGuest) addAll(GuestListening.recent.value)
            runCatching { addAll(OfflineStore.list().map(OfflineStore::toLocalTrack)) }
        }
        TrackIdentity.ResolutionContext(
            localTracks = locals,
            playlistItems = LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest),
            hasAudioPermission = hasPerm,
        )
    }

    internal fun resolveLocalTrack(
        item: GeneratedTrackItem,
        ctx: TrackIdentity.ResolutionContext,
    ): LocalTrack? = TrackIdentity.resolveLocalTrack(
        key = item.key,
        mediaUri = item.mediaUri,
        mediaStoreId = item.mediaStoreId,
        spotifyTrackId = item.spotifyTrackId,
        cachedLocalTrack = item.localTrack,
        ctx = ctx,
    )

    internal suspend fun resolveLocalIndex(context: Context): Map<Long, LocalTrack> = withContext(Dispatchers.IO) {
        val map = LinkedHashMap<Long, LocalTrack>()
        val hasPerm = LocalMusic.hasPermission(context)
        if (hasPerm) {
            runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList())
                .forEach { map[it.id] = it }
        }
        GuestListening.recent.value.forEach { t ->
            if (hasPerm || !TrackIdentity.requiresAudioPermission(t.uri.toString())) {
                map.putIfAbsent(t.id, t)
            }
        }
        runCatching { OfflineStore.list().map(OfflineStore::toLocalTrack) }.getOrDefault(emptyList())
            .forEach { map[it.id] = it }
        map
    }

    internal fun resolveLocalTrack(item: GeneratedTrackItem, localById: Map<Long, LocalTrack>): LocalTrack? =
        resolveLocalTrack(item, TrackIdentity.ResolutionContext(localTracks = localById.values.toList()))
}
