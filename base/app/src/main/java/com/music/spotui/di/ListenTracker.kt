package com.music.spotui.di

import android.os.SystemClock
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import java.util.UUID

/**
 * Tracks cumulative playing time for the current item, scoped to the session generation and
 * verified account owner captured when the listen starts (BUG-016).
 *
 * Persists a checkpoint once cumulative [playedMs] reaches [ListenHistory.MIN_PLAYED_MS] on pause,
 * and replaces that same stable [occurrenceId] checkpoint on later pauses, track/mode/owner
 * changes, or explicit [seal] using strictly monotonic deltas while preserving the original
 * [startedAtMs] timestamp and ignoring paused time and seeks.
 */
internal class ListenTracker(
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val currentGeneration: () -> Long = { 0L },
    private val currentOwnerKey: () -> String? = { null },
    private val requireVerifiedOwner: Boolean = false,
    private val onRecord: (ListenHistory.Listen, Boolean) -> Unit = { listen, guest ->
        ListenHistory.record(listen, guest = guest)
    },
    private val onRecordForOwner: ((ListenHistory.Listen, Boolean, String?) -> Unit)? = null,
    private val onPlaybackStart: ((key: String, song: SongsModel, source: ListenHistory.Source, atMs: Long, guest: Boolean, ownerKey: String?) -> Unit)? = null,
    private val nextOccurrenceId: () -> String = { UUID.randomUUID().toString() },
) {
    private data class PendingFlush(
        val listen: ListenHistory.Listen,
        val guest: Boolean,
        val ownerKey: String?,
        val generation: Long,
    )

    private data class PendingStart(
        val key: String,
        val song: SongsModel,
        val source: ListenHistory.Source,
        val atMs: Long,
        val guest: Boolean,
        val ownerKey: String?,
        val generation: Long,
    )

    private val stateLock = Any()
    private val writeLock = Any()
    private val pendingQueue = ArrayDeque<PendingFlush>()
    private val pendingStarts = ArrayDeque<PendingStart>()

    /** Test hook invoked between releasing [stateLock] and entering [drainWrites] in [update]. */
    internal var onBeforeDrainForTest: (() -> Unit)? = null

    private var key = ""
    private var song: SongsModel? = null
    private var source = ListenHistory.Source.SPOTIFY
    private var mediaUri = ""
    private var mediaStoreId: Long? = null
    private var occurrenceId = ""
    private var startedAtMs = 0L
    private var playedMs = 0L
    private var lastFlushedPlayedMs = 0L
    private var tickAt = 0L
    private var hasTick = false
    private var wasPlaying = false
    private var wasGuest = false
    private var ownerKey: String? = null
    private var listenGeneration = 0L
    private var startRecordedCurrent = false

    /** Callbacks from generations `<= retiredGeneration` are discarded as stale. */
    private var retiredGeneration = Long.MIN_VALUE

    /** Account flushes from generations `<= cancelledUpToGeneration` are dropped on forget. */
    private var cancelledUpToGeneration = Long.MIN_VALUE

    /**
     * Builds an additive/replacement checkpoint flush for the current occurrence whenever cumulative
     * [playedMs] meets [ListenHistory.MIN_PLAYED_MS] and has strictly advanced past [lastFlushedPlayedMs].
     * Preserves the original [startedAtMs] and stable [occurrenceId] across resume checkpoints.
     */
    private fun buildFlushLocked(fallbackOwnerKey: String? = null): PendingFlush? {
        val s = song ?: return null
        if (playedMs < ListenHistory.MIN_PLAYED_MS) return null
        if (playedMs <= lastFlushedPlayedMs) return null
        val resolvedOwner = if (wasGuest) null else (ownerKey ?: fallbackOwnerKey?.trim()?.ifBlank { null })
        if (requireVerifiedOwner && !wasGuest && resolvedOwner == null) return null
        val occ = occurrenceId.ifBlank { nextOccurrenceId().also { occurrenceId = it } }
        val originalAtMs = if (startedAtMs > 0L) startedAtMs else currentTimeMillis().also { startedAtMs = it }
        val cumulativeMs = playedMs
        val flush = PendingFlush(
            listen = ListenHistory.Listen(
                atMs = originalAtMs,
                key = key,
                title = s.title,
                artist = s.singer,
                album = s.album,
                cover = s.coverUri,
                playedMs = cumulativeMs,
                source = source,
                artists = ListenHistory.artistsOf(s.singer, s.artistIds),
                spotifyTrackId = s.spotifyTrackId,
                mediaUri = mediaUri,
                mediaStoreId = mediaStoreId,
                occurrenceId = occ,
            ),
            guest = wasGuest,
            ownerKey = resolvedOwner,
            generation = listenGeneration,
        )
        lastFlushedPlayedMs = cumulativeMs
        return flush
    }

    private fun startOccurrenceLocked(
        nextKey: String,
        nextSong: SongsModel?,
        nextSource: ListenHistory.Source,
        cleanMediaUri: String,
        cleanMediaStoreId: Long?,
        isPlaying: Boolean,
        isGuest: Boolean,
        cleanNextOwner: String?,
        generation: Long,
    ) {
        key = nextKey
        song = nextSong
        source = nextSource
        mediaUri = cleanMediaUri
        mediaStoreId = cleanMediaStoreId
        val activeItem = nextSong != null && nextKey.isNotBlank()
        occurrenceId = if (activeItem) nextOccurrenceId() else ""
        startedAtMs = if (activeItem && isPlaying) currentTimeMillis() else 0L
        playedMs = 0L
        lastFlushedPlayedMs = 0L
        wasGuest = isGuest
        ownerKey = cleanNextOwner
        listenGeneration = generation
        startRecordedCurrent = false
    }

    private fun resetStateLocked(nextGeneration: Long) {
        key = ""
        song = null
        source = ListenHistory.Source.SPOTIFY
        mediaUri = ""
        mediaStoreId = null
        occurrenceId = ""
        startedAtMs = 0L
        playedMs = 0L
        lastFlushedPlayedMs = 0L
        tickAt = 0L
        hasTick = false
        wasPlaying = false
        wasGuest = false
        ownerKey = null
        listenGeneration = nextGeneration
        startRecordedCurrent = false
    }

    private fun enqueueStartIfNeededLocked(
        nextKey: String,
        nextSong: SongsModel?,
        nextSource: ListenHistory.Source,
        isPlaying: Boolean,
        isGuest: Boolean,
        cleanNextOwner: String?,
        generation: Long,
    ): Boolean {
        if (onPlaybackStart == null || !isPlaying || nextSong == null || startRecordedCurrent) return false
        val resolvedOwner = if (isGuest) null else (cleanNextOwner ?: ownerKey)
        if (requireVerifiedOwner && !isGuest && resolvedOwner == null) return false
        startRecordedCurrent = true
        pendingStarts.addLast(
            PendingStart(
                key = nextKey,
                song = nextSong,
                source = nextSource,
                atMs = currentTimeMillis(),
                guest = isGuest,
                ownerKey = resolvedOwner,
                generation = generation,
            ),
        )
        return true
    }

    private fun drainWrites() {
        synchronized(writeLock) {
            while (true) {
                val nextStart = synchronized(stateLock) {
                    var candidate: PendingStart? = null
                    while (pendingStarts.isNotEmpty()) {
                        val item = pendingStarts.removeFirst()
                        if (!item.guest && item.generation <= cancelledUpToGeneration) continue
                        candidate = item
                        break
                    }
                    candidate
                }
                if (nextStart != null) {
                    if (!requireVerifiedOwner || nextStart.guest || !nextStart.ownerKey.isNullOrBlank()) {
                        onPlaybackStart?.invoke(
                            nextStart.key,
                            nextStart.song,
                            nextStart.source,
                            nextStart.atMs,
                            nextStart.guest,
                            nextStart.ownerKey,
                        )
                    }
                    continue
                }
                val next = synchronized(stateLock) {
                    var candidate: PendingFlush? = null
                    while (pendingQueue.isNotEmpty()) {
                        val item = pendingQueue.removeFirst()
                        if (!item.guest && item.generation <= cancelledUpToGeneration) continue
                        candidate = item
                        break
                    }
                    candidate
                } ?: break
                writeListen(next)
            }
        }
    }

    private fun writeListen(flush: PendingFlush) {
        if (requireVerifiedOwner && !flush.guest && flush.ownerKey.isNullOrBlank()) return
        val scoped = onRecordForOwner
        if (scoped != null) scoped(flush.listen, flush.guest, flush.ownerKey)
        else onRecord(flush.listen, flush.guest)
    }

    /**
     * Adds monotonic elapsed playing time since the last call (ignoring paused time and seeks).
     * Flushes a checkpoint on pause once cumulative [playedMs] >= [ListenHistory.MIN_PLAYED_MS],
     * and replaces that same stable [occurrenceId] checkpoint on subsequent pauses or item/mode/owner
     * change while preserving the original start timestamp.
     */
    fun update(
        nextKey: String,
        nextSong: SongsModel?,
        nextSource: ListenHistory.Source,
        isPlaying: Boolean,
        isGuest: Boolean,
        generation: Long = currentGeneration(),
        ownerKey: String? = if (isGuest) null else currentOwnerKey(),
        mediaUri: String = "",
        mediaStoreId: Long? = null,
    ) {
        val hasPending: Boolean = synchronized(stateLock) {
            if (generation <= retiredGeneration) return
            val hasActive = song != null || key.isNotBlank()
            if (hasActive && generation < listenGeneration) return

            val now = elapsedRealtime()
            val cleanNextOwner = if (isGuest) null else ownerKey?.trim()?.ifBlank { null }
            val cleanMediaUri = mediaUri.trim()
            val cleanMediaStoreId = mediaStoreId?.takeIf { it >= 0L }

            if (hasActive && generation > listenGeneration) {
                // Generation advanced without an explicit seal: never attribute gap time or carry
                // state across sessions; flush only already-accumulated eligible time for the old session.
                val oldFlush = buildFlushLocked()
                if (oldFlush != null) pendingQueue.addLast(oldFlush)
                startOccurrenceLocked(
                    nextKey = nextKey,
                    nextSong = nextSong,
                    nextSource = nextSource,
                    cleanMediaUri = cleanMediaUri,
                    cleanMediaStoreId = cleanMediaStoreId,
                    isPlaying = isPlaying,
                    isGuest = isGuest,
                    cleanNextOwner = cleanNextOwner,
                    generation = generation,
                )
                tickAt = now
                hasTick = true
                wasPlaying = isPlaying
                val startAdded = enqueueStartIfNeededLocked(nextKey, nextSong, nextSource, isPlaying, isGuest, cleanNextOwner, generation)
                return@synchronized oldFlush != null || startAdded
            }

            if (wasPlaying && hasTick) {
                val delta = (now - tickAt).coerceAtLeast(0L)
                playedMs += delta
            }
            val ownerChanged = !isGuest && !wasGuest && this.ownerKey != null && cleanNextOwner != null && cleanNextOwner != this.ownerKey
            var flush: PendingFlush? = null
            val recordingChanged = this.mediaUri.isNotBlank() && cleanMediaUri.isNotBlank() &&
                this.mediaUri != cleanMediaUri
            if (!hasActive || nextKey != key || nextSong == null || isGuest != wasGuest || ownerChanged || recordingChanged) {
                if (hasActive) flush = buildFlushLocked()
                startOccurrenceLocked(
                    nextKey = nextKey,
                    nextSong = nextSong,
                    nextSource = nextSource,
                    cleanMediaUri = cleanMediaUri,
                    cleanMediaStoreId = cleanMediaStoreId,
                    isPlaying = isPlaying,
                    isGuest = isGuest,
                    cleanNextOwner = cleanNextOwner,
                    generation = generation,
                )
            } else {
                if (this.mediaUri.isBlank() && cleanMediaUri.isNotBlank()) this.mediaUri = cleanMediaUri
                if (this.mediaStoreId == null && cleanMediaStoreId != null) this.mediaStoreId = cleanMediaStoreId
                if (!isGuest && this.ownerKey == null && cleanNextOwner != null) {
                    this.ownerKey = cleanNextOwner
                }
                if (isPlaying && startedAtMs == 0L) {
                    startedAtMs = currentTimeMillis()
                }
                if (wasPlaying && !isPlaying && playedMs >= ListenHistory.MIN_PLAYED_MS && playedMs > lastFlushedPlayedMs) {
                    // Persist cumulative checkpoint on pause so process death keeps earned listening
                    // time while later resume + pause/close replaces this same occurrence cleanly.
                    flush = buildFlushLocked()
                }
            }
            if (flush != null) pendingQueue.addLast(flush)
            val startAdded = enqueueStartIfNeededLocked(nextKey, nextSong, nextSource, isPlaying, isGuest, cleanNextOwner, generation)
            tickAt = if (hasTick) maxOf(tickAt, now) else now
            hasTick = true
            wasPlaying = isPlaying
            flush != null || startAdded
        }
        if (hasPending) {
            onBeforeDrainForTest?.invoke()
            drainWrites()
        }
    }

    /**
     * Closes [retiredGeneration] before parking or clearing account history:
     * - When [flushEligible] is true (account switch / session lost), commits any eligible
     *   in-progress listen for the leaving owner before returning.
     * - When [flushEligible] is false (logout / forget), cancels pending account flushes for
     *   `<= retiredGeneration` without writing the in-progress listen.
     * - Drains every queued and in-flight write, discards future callbacks from `<= retiredGeneration`,
     *   and resets the playback timebase so the next session starts at zero.
     */
    fun seal(
        retiredGeneration: Long,
        flushEligible: Boolean,
        fallbackOwnerKey: String? = null,
    ) {
        synchronized(stateLock) {
            if (retiredGeneration > this.retiredGeneration) {
                this.retiredGeneration = retiredGeneration
            }
            if (!flushEligible && retiredGeneration > this.cancelledUpToGeneration) {
                this.cancelledUpToGeneration = retiredGeneration
            }
            val hasActive = song != null || key.isNotBlank()
            val flush = if (hasActive && listenGeneration <= retiredGeneration) {
                val now = elapsedRealtime()
                if (wasPlaying && hasTick) playedMs += (now - tickAt).coerceAtLeast(0L)
                if (flushEligible) buildFlushLocked(fallbackOwnerKey) else null
            } else {
                null
            }
            if (flush != null) pendingQueue.addLast(flush)
            if (!flushEligible) {
                pendingQueue.removeAll { !it.guest && it.generation <= this.cancelledUpToGeneration }
                pendingStarts.removeAll { !it.guest && it.generation <= this.cancelledUpToGeneration }
            }
            resetStateLocked(nextGeneration = maxOf(currentGeneration(), retiredGeneration + 1L))
        }
        drainWrites()
    }

    /** Drains queued writes and clears current tracking state without retiring future generations (tests). */
    internal fun resetAndDrain() {
        synchronized(stateLock) {
            pendingQueue.clear()
            pendingStarts.clear()
            retiredGeneration = Long.MIN_VALUE
            cancelledUpToGeneration = Long.MIN_VALUE
            resetStateLocked(nextGeneration = currentGeneration())
        }
        drainWrites()
    }
}
