package com.music.spotui.di

import android.os.SystemClock
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory

/**
 * Tracks continuous listening time for the current item, scoped to the session generation and
 * verified account owner captured when the listen starts. Flushes a [ListenHistory.Listen] on
 * track/mode/owner change, eligible pause, or explicit [seal] before an account switch.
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
    private var playedMs = 0L
    private var tickAt = 0L
    private var hasTick = false
    private var wasPlaying = false
    private var wasGuest = false
    private var ownerKey: String? = null
    private var listenGeneration = 0L
    private var recordedCurrent = false
    private var startRecordedCurrent = false

    /** Callbacks from generations `<= retiredGeneration` are discarded as stale. */
    private var retiredGeneration = Long.MIN_VALUE

    /** Account flushes from generations `<= cancelledUpToGeneration` are dropped on forget. */
    private var cancelledUpToGeneration = Long.MIN_VALUE

    private fun buildFlushLocked(fallbackOwnerKey: String? = null): PendingFlush? {
        val s = song ?: return null
        if (recordedCurrent) return null
        if (playedMs < ListenHistory.MIN_PLAYED_MS) return null
        val resolvedOwner = if (wasGuest) null else (ownerKey ?: fallbackOwnerKey?.trim()?.ifBlank { null })
        if (requireVerifiedOwner && !wasGuest && resolvedOwner == null) return null
        val flush = PendingFlush(
            listen = ListenHistory.Listen(
                atMs = currentTimeMillis(),
                key = key,
                title = s.title,
                artist = s.singer,
                album = s.album,
                cover = s.coverUri,
                playedMs = playedMs,
                source = source,
                artists = ListenHistory.artistsOf(s.singer, s.artistIds),
                spotifyTrackId = s.spotifyTrackId,
                mediaUri = mediaUri,
                mediaStoreId = mediaStoreId,
            ),
            guest = wasGuest,
            ownerKey = resolvedOwner,
            generation = listenGeneration,
        )
        recordedCurrent = true
        playedMs = 0L
        return flush
    }

    private fun resetStateLocked(nextGeneration: Long) {
        key = ""
        song = null
        source = ListenHistory.Source.SPOTIFY
        mediaUri = ""
        mediaStoreId = null
        playedMs = 0L
        tickAt = 0L
        hasTick = false
        wasPlaying = false
        wasGuest = false
        ownerKey = null
        listenGeneration = nextGeneration
        recordedCurrent = false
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
     * Adds the time played since the last call; a new [nextKey], [isGuest], owner, or an eligible
     * pause flushes the listen. Late callbacks from retired or older generations are discarded.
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
                val oldFlush = if (!recordedCurrent) buildFlushLocked() else null
                if (oldFlush != null) pendingQueue.addLast(oldFlush)
                key = nextKey
                song = nextSong
                source = nextSource
                this.mediaUri = cleanMediaUri
                this.mediaStoreId = cleanMediaStoreId
                playedMs = 0L
                tickAt = now
                hasTick = true
                wasPlaying = isPlaying
                wasGuest = isGuest
                this.ownerKey = cleanNextOwner
                listenGeneration = generation
                recordedCurrent = false
                startRecordedCurrent = false
                val startAdded = enqueueStartIfNeededLocked(nextKey, nextSong, nextSource, isPlaying, isGuest, cleanNextOwner, generation)
                return@synchronized oldFlush != null || startAdded
            }

            if (wasPlaying && hasTick) playedMs += (now - tickAt).coerceAtLeast(0L)
            val ownerChanged = !isGuest && !wasGuest && this.ownerKey != null && cleanNextOwner != null && cleanNextOwner != this.ownerKey
            var flush: PendingFlush? = null
            val recordingChanged = this.mediaUri.isNotBlank() && cleanMediaUri.isNotBlank() &&
                this.mediaUri != cleanMediaUri
            if (!hasActive || nextKey != key || isGuest != wasGuest || ownerChanged || recordingChanged) {
                if (hasActive && !recordedCurrent) flush = buildFlushLocked()
                key = nextKey
                song = nextSong
                source = nextSource
                this.mediaUri = cleanMediaUri
                this.mediaStoreId = cleanMediaStoreId
                playedMs = 0L
                wasGuest = isGuest
                this.ownerKey = cleanNextOwner
                listenGeneration = generation
                recordedCurrent = false
                startRecordedCurrent = false
            } else {
                if (this.mediaUri.isBlank() && cleanMediaUri.isNotBlank()) this.mediaUri = cleanMediaUri
                if (this.mediaStoreId == null && cleanMediaStoreId != null) this.mediaStoreId = cleanMediaStoreId
                if (!isGuest && this.ownerKey == null && cleanNextOwner != null) {
                    this.ownerKey = cleanNextOwner
                }
                if (wasPlaying && !isPlaying && !recordedCurrent && playedMs >= ListenHistory.MIN_PLAYED_MS) {
                    // Flush eligible listens on pause so the last song of a session is not lost if
                    // Android terminates the process while paused; [recordedCurrent] prevents double-counting.
                    flush = buildFlushLocked()
                }
            }
            if (flush != null) pendingQueue.addLast(flush)
            val startAdded = enqueueStartIfNeededLocked(nextKey, nextSong, nextSource, isPlaying, isGuest, cleanNextOwner, generation)
            tickAt = now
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
            if (!hasActive || listenGeneration <= retiredGeneration) {
                resetStateLocked(retiredGeneration)
            }
        }
        drainWrites()
    }

    /** Resets in-memory tracking state and drains any queued or in-flight writes without retiring a new generation. */
    fun resetAndDrain() {
        synchronized(stateLock) {
            resetStateLocked(currentGeneration())
        }
        drainWrites()
    }
}
