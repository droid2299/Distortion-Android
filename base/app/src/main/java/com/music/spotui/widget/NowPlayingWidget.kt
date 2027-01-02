package com.music.spotui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import app.myspoti.MainActivity
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.di.SessionActions
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Home screen widget (4x1): the current track with previous, play / pause and next.
 * [show] is called with each now-playing change; the buttons drive [SongPlayer] only
 * while bound to a verified active session, and open the app when cold or retired.
 */
class NowPlayingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        syncSessionState(app)
        render(app, manager, ids)
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PREVIOUS, ACTION_TOGGLE, ACTION_NEXT -> handleControlAction(context, intent)
            else -> super.onReceive(context, intent)
        }
    }

    internal data class SessionStamp(
        val accountGeneration: Long,
        val playerGeneration: Int,
        val guestMode: Boolean,
    )

    internal interface SessionBridge {
        fun currentStamp(): SessionStamp
        fun hasActiveSession(context: Context): Boolean
        fun isPlaying(): Boolean
        fun play(by: String)
        fun pause(by: String)
        fun next(by: String)
        fun previous(by: String)
    }

    internal fun interface ArtworkLoader {
        suspend fun load(context: Context, url: String): Bitmap?
    }

    internal data class Shown(
        val title: String = "",
        val artist: String = "",
        val coverUrl: String? = null,
        val playing: Boolean = false,
        val hasActiveSession: Boolean = false,
        val sessionStamp: SessionStamp? = null,
        val controlGeneration: Long = 0L,
    ) {
        companion object {
            val EMPTY = Shown()
        }
    }

    companion object {
        internal const val ACTION_PREVIOUS = "app.myspoti.widget.PREVIOUS"
        internal const val ACTION_TOGGLE = "app.myspoti.widget.TOGGLE"
        internal const val ACTION_NEXT = "app.myspoti.widget.NEXT"
        internal const val EXTRA_SESSION_GENERATION = "app.distortion.music.WIDGET_SESSION_GENERATION"

        private object DefaultSessionBridge : SessionBridge {
            override fun currentStamp(): SessionStamp = SessionStamp(
                accountGeneration = SessionActions.generation,
                playerGeneration = SongPlayer.sessionGeneration(),
                guestMode = GuestSession.active,
            )

            override fun hasActiveSession(context: Context): Boolean =
                SongPlayer.hasActiveWidgetSession(context)

            override fun isPlaying(): Boolean = SongPlayer.isPlaying()
            override fun play(by: String) = SongPlayer.play(by = by)
            override fun pause(by: String) = SongPlayer.pause(by = by)
            override fun next(by: String) = SongPlayer.next(by = by)
            override fun previous(by: String) = SongPlayer.previous(by = by)
        }

        private val http by lazy {
            com.music.spotui.data.AppHttp.client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
        }

        private object DefaultArtworkLoader : ArtworkLoader {
            override suspend fun load(context: Context, url: String): Bitmap? =
                http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    BitmapFactory.decodeStream(r.body.byteStream())?.let { decoded ->
                        val scaled = Bitmap.createScaledBitmap(decoded, 168, 168, true)
                        WidgetSupport.roundedBitmap(scaled, cornerRadiusPx = 30f).also {
                            if (scaled !== decoded) scaled.recycle()
                        }
                    }
                }
        }

        private val stateLock = Any()
        @Volatile private var shown: Shown = Shown.EMPTY
        @Volatile private var cover: Bitmap? = null
        @Volatile private var coverUrl: String? = null
        @Volatile private var coverJob: Job? = null
        private val artGeneration = AtomicLong(0L)
        private val controlGeneration = AtomicLong(1L)

        private var io: CoroutineScope = com.music.spotui.data.AppHttp.appScope("NowPlayingWidget", Dispatchers.IO)

        internal var sessionBridge: SessionBridge = DefaultSessionBridge
        internal var artworkLoader: ArtworkLoader = DefaultArtworkLoader
        internal var appLauncher: (Context) -> Boolean = ::launchApp

        internal fun setIoDispatcherForTest(dispatcher: CoroutineDispatcher) {
            synchronized(stateLock) {
                coverJob?.cancel()
                coverJob = null
                io = CoroutineScope(SupervisorJob() + dispatcher)
            }
        }

        internal fun currentShownForTest(): Shown = synchronized(stateLock) { shown }
        internal fun currentCoverForTest(): Bitmap? = synchronized(stateLock) { cover }
        internal fun currentControlGenerationForTest(): Long = controlGeneration.get()

        internal fun resetForTest() {
            synchronized(stateLock) {
                coverJob?.cancel()
                coverJob = null
                artGeneration.incrementAndGet()
                controlGeneration.incrementAndGet()
                shown = Shown.EMPTY
                cover = null
                coverUrl = null
                io = com.music.spotui.data.AppHttp.appScope("NowPlayingWidget", Dispatchers.IO)
            }
            sessionBridge = DefaultSessionBridge
            artworkLoader = DefaultArtworkLoader
            appLauncher = ::launchApp
        }

        /**
         * Resets shown metadata and cover cache, invalidates outstanding artwork jobs and
         * previous-session control intents, and redraws any attached widgets with the neutral
         * placeholder while retaining all widget IDs.
         */
        fun clearSession(context: Context? = null) {
            synchronized(stateLock) {
                resetStateLocked()
            }
            val app = context?.applicationContext ?: return
            refreshWidgets(app)
        }

        /** The track on screen changed (or its play state): redraw the widgets, if any. */
        fun show(context: Context, title: String, artist: String, coverUrl: String?, playing: Boolean) {
            show(context, title, artist, coverUrl, playing, sessionBridge.currentStamp())
        }

        internal fun show(
            context: Context,
            title: String,
            artist: String,
            coverUrl: String?,
            playing: Boolean,
            sessionStamp: SessionStamp,
        ) {
            val app = context.applicationContext
            val currentStamp = sessionBridge.currentStamp()
            // Reject stale updates coming from a retired session generation.
            if (sessionStamp != currentStamp) return

            val verified = sessionBridge.hasActiveSession(app)
            val emptyMetadata = title.isBlank() && artist.isBlank() && coverUrl.isNullOrBlank() && !playing
            if (!verified || emptyMetadata) {
                val cleared = synchronized(stateLock) {
                    val hadState = shown.hasActiveSession || cover != null || this.coverUrl != null
                    if (hadState) resetStateLocked()
                    hadState
                }
                if (cleared) refreshWidgets(app)
                return
            }

            val normalizedCover = coverUrl?.takeIf { it.isNotBlank() }
            val (changed, loadArtGen, loadControlGen) = synchronized(stateLock) {
                val sessionChanged = shown.hasActiveSession && shown.sessionStamp != currentStamp
                if (sessionChanged) {
                    resetStateLocked()
                }
                val ctrlGen = if (shown.hasActiveSession) shown.controlGeneration else controlGeneration.get()
                val next = Shown(
                    title = title,
                    artist = artist,
                    coverUrl = normalizedCover,
                    playing = playing,
                    hasActiveSession = true,
                    sessionStamp = currentStamp,
                    controlGeneration = ctrlGen,
                )
                if (next == shown) {
                    Triple(false, 0L, ctrlGen)
                } else {
                    val artChanged = normalizedCover != shown.coverUrl
                    if (artChanged) {
                        coverJob?.cancel()
                        coverJob = null
                        artGeneration.incrementAndGet()
                        if (normalizedCover == null || normalizedCover != this.coverUrl) {
                            cover = null
                            this.coverUrl = null
                        }
                    }
                    shown = next
                    Triple(true, artGeneration.get(), ctrlGen)
                }
            }
            if (!changed) return

            val (manager, ids) = widgetIds(app) ?: return
            if (ids.isEmpty()) return
            render(app, manager, ids)

            if (normalizedCover != null && normalizedCover != this.coverUrl) {
                val job = io.launch {
                    val bmp = try {
                        artworkLoader.load(app, normalizedCover)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    } ?: return@launch
                    val shouldPublish = synchronized(stateLock) {
                        val liveStamp = sessionBridge.currentStamp()
                        val stillValid = loadArtGen == artGeneration.get() &&
                            shown.hasActiveSession &&
                            shown.controlGeneration == loadControlGen &&
                            shown.sessionStamp == currentStamp &&
                            liveStamp == currentStamp &&
                            shown.coverUrl == normalizedCover &&
                            sessionBridge.hasActiveSession(app)
                        if (!stillValid) {
                            false
                        } else {
                            cover = bmp
                            this@Companion.coverUrl = normalizedCover
                            true
                        }
                    }
                    if (!shouldPublish) return@launch
                    val (latestManager, latestIds) = widgetIds(app) ?: return@launch
                    if (latestIds.isNotEmpty()) render(app, latestManager, latestIds)
                }
                synchronized(stateLock) {
                    if (loadArtGen == artGeneration.get()) {
                        coverJob = job
                    } else {
                        job.cancel()
                    }
                }
            }
        }

        private fun handleControlAction(context: Context, intent: Intent) {
            val app = context.applicationContext
            val action = intent.action ?: return
            val currentStamp = sessionBridge.currentStamp()
            val hasLiveSession = sessionBridge.hasActiveSession(app)
            val intentGen = if (intent.hasExtra(EXTRA_SESSION_GENERATION)) {
                intent.getLongExtra(EXTRA_SESSION_GENERATION, -1L)
            } else {
                null
            }
            val canDispatch = synchronized(stateLock) {
                val stampMatches = shown.hasActiveSession && shown.sessionStamp == currentStamp
                val genMatches = intentGen == null || intentGen == shown.controlGeneration
                if (!hasLiveSession || !stampMatches || !genMatches) {
                    if (!hasLiveSession || (shown.hasActiveSession && shown.sessionStamp != currentStamp)) {
                        resetStateLocked()
                    }
                    false
                } else {
                    true
                }
            }
            if (!canDispatch) {
                refreshWidgets(app)
                appLauncher(app)
                return
            }
            when (action) {
                ACTION_PREVIOUS -> sessionBridge.previous("widget")
                ACTION_TOGGLE -> if (sessionBridge.isPlaying()) sessionBridge.pause("widget") else sessionBridge.play("widget")
                ACTION_NEXT -> sessionBridge.next("widget")
            }
        }

        private fun syncSessionState(app: Context) {
            val currentStamp = sessionBridge.currentStamp()
            val hasLiveSession = sessionBridge.hasActiveSession(app)
            synchronized(stateLock) {
                if (shown.hasActiveSession && (shown.sessionStamp != currentStamp || !hasLiveSession)) {
                    resetStateLocked()
                }
            }
        }

        private fun resetStateLocked() {
            coverJob?.cancel()
            coverJob = null
            artGeneration.incrementAndGet()
            controlGeneration.incrementAndGet()
            shown = Shown.EMPTY
            cover = null
            coverUrl = null
        }

        private fun refreshWidgets(app: Context) {
            val (manager, ids) = widgetIds(app) ?: return
            if (ids.isEmpty()) return
            render(app, manager, ids)
        }

        private fun widgetIds(app: Context): Pair<AppWidgetManager, IntArray>? = runCatching {
            val manager = AppWidgetManager.getInstance(app) ?: return null
            val ids = manager.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
            manager to ids
        }.getOrNull()

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val (s, bmp) = synchronized(stateLock) {
                val activeCover = cover?.takeIf { !it.isRecycled && shown.hasActiveSession && coverUrl == shown.coverUrl }
                shown to activeCover
            }
            val openPending = openPendingIntent(context)
            val views = RemoteViews(context.packageName, R.layout.widget_now_playing).apply {
                if (s.hasActiveSession) {
                    setTextViewText(R.id.widget_title, s.title.ifBlank { context.getString(R.string.app_name) })
                    setTextViewText(R.id.widget_artist, s.artist)
                    if (bmp != null) setImageViewBitmap(R.id.widget_cover, bmp) else setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
                    setImageViewResource(R.id.widget_play, if (s.playing) app.myspoti.host.android.R.drawable.msp_ic_pause else app.myspoti.host.android.R.drawable.msp_ic_play)
                    setOnClickPendingIntent(R.id.widget_previous, action(context, ACTION_PREVIOUS, 1, s.controlGeneration))
                    setOnClickPendingIntent(R.id.widget_play, action(context, ACTION_TOGGLE, 2, s.controlGeneration))
                    setOnClickPendingIntent(R.id.widget_next, action(context, ACTION_NEXT, 3, s.controlGeneration))
                } else {
                    setTextViewText(R.id.widget_title, context.getString(R.string.app_name))
                    setTextViewText(R.id.widget_artist, "")
                    setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
                    setImageViewResource(R.id.widget_play, app.myspoti.host.android.R.drawable.msp_ic_play)
                    setOnClickPendingIntent(R.id.widget_previous, openPending)
                    setOnClickPendingIntent(R.id.widget_play, openPending)
                    setOnClickPendingIntent(R.id.widget_next, openPending)
                }
                setOnClickPendingIntent(R.id.widget_root, openPending)
            }
            manager.updateAppWidget(ids, views)
        }

        private fun action(context: Context, action: String, code: Int, sessionGeneration: Long) = PendingIntent.getBroadcast(
            context,
            code,
            Intent(context, NowPlayingWidget::class.java)
                .setAction(action)
                .putExtra(EXTRA_SESSION_GENERATION, sessionGeneration),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun openPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            4,
            launchIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun launchIntent(context: Context): Intent {
            val base = context.packageManager?.getLaunchIntentForPackage(context.packageName)
                ?: Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
            return base.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }

        private fun launchApp(context: Context): Boolean = runCatching {
            context.startActivity(launchIntent(context))
            true
        }.getOrDefault(false)
    }
}
