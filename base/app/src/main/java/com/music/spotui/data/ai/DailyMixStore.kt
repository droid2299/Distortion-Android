package com.music.spotui.data.ai

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.data.GuestSession
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.di.SessionActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * In-memory cache of the current on-device [DailyMixSnapshot] for both Signed-In and Guest modes.
 * Recomputes off the main thread whenever the date, time slot, account/guest mode, or listen count changes.
 */
object DailyMixStore {
    private data class CacheKey(
        val isGuest: Boolean,
        val sessionGen: Long,
        val date: LocalDate,
        val slot: DaySlot,
        val historyRevision: Long,
        val guestRecentUris: List<String>,
        val hasAudioPermission: Boolean,
    )

    private val mutableSnapshot = MutableStateFlow<DailyMixSnapshot?>(null)
    val snapshot: StateFlow<DailyMixSnapshot?> = mutableSnapshot
    private val publishLock = Any()
    private val requestSeq = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var lastKey: CacheKey? = null

    suspend fun ensureLoaded(context: Context, isGuest: Boolean = GuestSession.active, force: Boolean = false): DailyMixSnapshot =
        ensureLoaded(context, isGuest, force, LocalAudioFeatureIndex::lookup)

    internal suspend fun ensureLoaded(
        context: Context,
        isGuest: Boolean,
        force: Boolean = false,
        featureLookup: (String, String, LocalTrack?) -> AudioProfile?,
    ): DailyMixSnapshot {
        val reqId = requestSeq.incrementAndGet()
        val nowMs = System.currentTimeMillis()
        val zoned = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        val today = zoned.toLocalDate()
        val slot = DaySlot.ofHour(zoned.hour)
        val startSessionGen = SessionActions.generation
        val historyRevision = ListenHistory.revision.value
        val listens = withContext(Dispatchers.IO) {
            if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        }
        val guestRecent = if (isGuest) GuestListening.recent.value else emptyList()
        val hasAudioPermission = LocalMusic.hasPermission(context)
        val key = CacheKey(
            isGuest = isGuest,
            sessionGen = startSessionGen,
            date = today,
            slot = slot,
            historyRevision = historyRevision,
            guestRecentUris = guestRecent.map { it.uri.toString() },
            hasAudioPermission = hasAudioPermission,
        )
        val cached = mutableSnapshot.value
        if (!force && cached != null && lastKey == key) return cached

        val (localTracks, identityContext) = withContext(Dispatchers.IO) {
            LocalPlaylists.init(context)
            val fromDevice = if (hasAudioPermission) {
                runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val merged = (fromDevice + guestRecent).distinctBy { TrackIdentity.canonicalKeyOf(it) }
            val playlistItems = LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest)
            merged to TrackIdentity.ResolutionContext(
                localTracks = merged,
                playlistItems = playlistItems,
                hasAudioPermission = hasAudioPermission,
            )
        }
        val computed = withContext(Dispatchers.Default) {
            DailyMixEngine.generate(
                listens = listens,
                isGuest = isGuest,
                nowMs = nowMs,
                featureLookup = featureLookup,
                guestSupplement = localTracks,
                identityContext = identityContext,
            )
        }
        synchronized(publishLock) {
            val stillCurrent = reqId == requestSeq.get() &&
                SessionActions.generation == startSessionGen &&
                ListenHistory.revision.value == historyRevision
            if (stillCurrent) {
                lastKey = key
                mutableSnapshot.value = computed
                return computed
            }
            return mutableSnapshot.value ?: computed
        }
    }

    fun find(id: String): GeneratedMix? = mutableSnapshot.value?.find(id)

    fun invalidate() {
        requestSeq.incrementAndGet()
        synchronized(publishLock) {
            lastKey = null
            mutableSnapshot.value = null
        }
    }
}

@Composable
fun rememberDailyMixes(isGuest: Boolean = GuestSession.active): DailyMixSnapshot? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val guestRecent by GuestListening.recent.collectAsState()
    val historyRevision by ListenHistory.revision.collectAsState()
    val snapshot by DailyMixStore.snapshot.collectAsState()
    LaunchedEffect(isGuest, SessionActions.generation, guestRecent, historyRevision, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                DailyMixStore.ensureLoaded(context, isGuest = isGuest)
                delay(60_000)
            }
        }
    }
    return snapshot?.takeIf { it.isGuest == isGuest }
}
