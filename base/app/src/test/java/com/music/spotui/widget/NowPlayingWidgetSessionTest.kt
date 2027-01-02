package com.music.spotui.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * TC-BUG-037A / TC-BUG-037B verification for NowPlayingWidget session isolation:
 * - Resets shown metadata, cover cache, and outstanding artwork jobs on session/generation change.
 * - Rebinds only verified current sessions and discards delayed artwork after logout.
 * - Cold controls and stale-generation control intents safely open the app instead of dispatching
 *   to retired or empty sessions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NowPlayingWidgetSessionTest {

    private lateinit var app: Application
    private lateinit var manager: AppWidgetManager
    private lateinit var fakeSession: FakeSessionBridge
    private val launchedApps = CopyOnWriteArrayList<Context>()
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private class FakeSessionBridge(
        var accountGen: Long = 1L,
        var playerGen: Int = 1,
        var guestMode: Boolean = false,
        var activeSession: Boolean = true,
        var playing: Boolean = false,
    ) : NowPlayingWidget.SessionBridge {
        val dispatched = CopyOnWriteArrayList<String>()

        override fun currentStamp() = NowPlayingWidget.SessionStamp(accountGen, playerGen, guestMode)
        override fun hasActiveSession(context: Context): Boolean = activeSession
        override fun isPlaying(): Boolean = playing
        override fun play(by: String) { dispatched += "play:$by" }
        override fun pause(by: String) { dispatched += "pause:$by" }
        override fun next(by: String) { dispatched += "next:$by" }
        override fun previous(by: String) { dispatched += "previous:$by" }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        manager = AppWidgetManager.getInstance(app)
        NowPlayingWidget.resetForTest()
        NowPlayingWidget.setIoDispatcherForTest(ioExecutor.asCoroutineDispatcher())
        fakeSession = FakeSessionBridge()
        NowPlayingWidget.sessionBridge = fakeSession
        launchedApps.clear()
        NowPlayingWidget.appLauncher = { ctx ->
            launchedApps += ctx
            true
        }
        app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        GuestSession.set(app, false)
    }

    @After
    fun tearDown() {
        NowPlayingWidget.resetForTest()
        app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        GuestSession.set(app, false)
        ioExecutor.shutdownNow()
    }

    private fun attachWidget(): Int {
        val shadow = Shadows.shadowOf(manager)
        return shadow.createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
    }

    private fun solidBitmap(color: Int): Bitmap =
        Bitmap.createBitmap(168, 168, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun awaitIoIdle() {
        val latch = CountDownLatch(1)
        ioExecutor.execute { latch.countDown() }
        assertTrue("IO executor did not drain in time", latch.await(5, TimeUnit.SECONDS))
    }

    private fun renderedTitle(widgetId: Int): String =
        Shadows.shadowOf(manager).getViewFor(widgetId).findViewById<TextView>(R.id.widget_title).text.toString()

    private fun renderedArtist(widgetId: Int): String =
        Shadows.shadowOf(manager).getViewFor(widgetId).findViewById<TextView>(R.id.widget_artist).text.toString()

    private fun renderedCoverBitmap(widgetId: Int): Bitmap? {
        val iv = Shadows.shadowOf(manager).getViewFor(widgetId).findViewById<ImageView>(R.id.widget_cover)
        return (iv.drawable as? BitmapDrawable)?.bitmap
    }

    @Test
    fun tcBug037a_logoutAndGuestTransitionResetMetadataCoverAndRetainWidgetIds() {
        val widgetId = attachWidget()
        val artA = solidBitmap(Color.RED)
        NowPlayingWidget.artworkLoader = NowPlayingWidget.ArtworkLoader { _, _ -> artA }

        // Account A paused track A is visible on the widget.
        NowPlayingWidget.show(app, "Track A", "Artist A", "https://example.test/a.jpg", playing = false)
        awaitIoIdle()

        assertEquals("Track A", renderedTitle(widgetId))
        assertEquals("Artist A", renderedArtist(widgetId))
        assertEquals(artA, NowPlayingWidget.currentCoverForTest())
        assertEquals(artA, renderedCoverBitmap(widgetId))

        // Logout advances generation, ends session, and clears widget session.
        fakeSession.accountGen++
        fakeSession.playerGen++
        fakeSession.activeSession = false
        NowPlayingWidget.clearSession(app)

        // Switch to guest before playing anything.
        fakeSession.guestMode = true
        GuestSession.set(app, true)

        assertEquals(app.getString(R.string.app_name), renderedTitle(widgetId))
        assertEquals("", renderedArtist(widgetId))
        assertNull(NowPlayingWidget.currentCoverForTest())
        assertFalse(NowPlayingWidget.currentShownForTest().hasActiveSession)
        // Widget IDs must be retained across logout/reset.
        val ids = manager.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
        assertTrue(ids.contains(widgetId))
    }

    @Test
    fun tcBug037a_coldControlsOpenAppWithoutDispatchingToRetiredOrEmptySession() {
        val widgetId = attachWidget()
        val widget = NowPlayingWidget()

        // Cold state: no active session exists.
        fakeSession.activeSession = false
        widget.onUpdate(app, manager, intArrayOf(widgetId))

        for (action in listOf(NowPlayingWidget.ACTION_PREVIOUS, NowPlayingWidget.ACTION_TOGGLE, NowPlayingWidget.ACTION_NEXT)) {
            widget.onReceive(app, Intent(app, NowPlayingWidget::class.java).setAction(action))
        }

        assertTrue("Cold controls must not dispatch playback commands", fakeSession.dispatched.isEmpty())
        assertEquals("Each cold control tap must open the app", 3, launchedApps.size)
    }

    @Test
    fun tcBug037a_activeSessionControlsDispatchAndRetiredGenerationIntentIsRejected() {
        attachWidget()
        val widget = NowPlayingWidget()
        fakeSession.activeSession = true
        fakeSession.playing = false

        NowPlayingWidget.show(app, "Track A", "Artist A", null, playing = false)
        val genA = NowPlayingWidget.currentShownForTest().controlGeneration

        // Matching generation dispatches play/pause/next/previous.
        widget.onReceive(app, Intent(app, NowPlayingWidget::class.java)
            .setAction(NowPlayingWidget.ACTION_TOGGLE)
            .putExtra(NowPlayingWidget.EXTRA_SESSION_GENERATION, genA))
        fakeSession.playing = true
        widget.onReceive(app, Intent(app, NowPlayingWidget::class.java)
            .setAction(NowPlayingWidget.ACTION_TOGGLE)
            .putExtra(NowPlayingWidget.EXTRA_SESSION_GENERATION, genA))
        widget.onReceive(app, Intent(app, NowPlayingWidget::class.java)
            .setAction(NowPlayingWidget.ACTION_NEXT)
            .putExtra(NowPlayingWidget.EXTRA_SESSION_GENERATION, genA))
        widget.onReceive(app, Intent(app, NowPlayingWidget::class.java)
            .setAction(NowPlayingWidget.ACTION_PREVIOUS)
            .putExtra(NowPlayingWidget.EXTRA_SESSION_GENERATION, genA))

        assertEquals(listOf("play:widget", "pause:widget", "next:widget", "previous:widget"), fakeSession.dispatched)
        assertTrue(launchedApps.isEmpty())

        // Logout -> Account B signs in with a new session generation.
        fakeSession.dispatched.clear()
        fakeSession.accountGen++
        fakeSession.playerGen++
        NowPlayingWidget.clearSession(app)
        fakeSession.activeSession = true
        NowPlayingWidget.show(app, "Track B", "Artist B", null, playing = true)
        val genB = NowPlayingWidget.currentShownForTest().controlGeneration
        assertTrue(genB > genA)

        // Late/stale intent from Session A arrives during Session B: must be rejected and preserve Session B.
        widget.onReceive(app, Intent(app, NowPlayingWidget::class.java)
            .setAction(NowPlayingWidget.ACTION_NEXT)
            .putExtra(NowPlayingWidget.EXTRA_SESSION_GENERATION, genA))

        assertTrue("Stale session intent must never dispatch commands", fakeSession.dispatched.isEmpty())
        assertEquals(1, launchedApps.size)
        assertEquals("Track B", NowPlayingWidget.currentShownForTest().title)
    }

    @Test
    fun tcBug037b_delayedArtworkAfterLogoutAndLauncherRecreateLeavesOnlyNeutralPlaceholder() {
        val widgetId = attachWidget()
        val started = CountDownLatch(1)
        val releaseArt = CompletableDeferred<Bitmap>()
        val artCompleted = CountDownLatch(1)
        val staleArt = solidBitmap(Color.BLUE)

        // Simulate a slow artwork loader that finishes even after cancellation (non-cancellable I/O).
        NowPlayingWidget.artworkLoader = NowPlayingWidget.ArtworkLoader { _, _ ->
            withContext(NonCancellable) {
                started.countDown()
                val bmp = releaseArt.await()
                artCompleted.countDown()
                bmp
            }
        }

        NowPlayingWidget.show(app, "Secret Track", "Secret Artist", "https://example.test/secret.jpg", playing = false)
        assertTrue("Artwork load did not start", started.await(5, TimeUnit.SECONDS))

        // User logs out before artwork finishes downloading.
        fakeSession.accountGen++
        fakeSession.playerGen++
        fakeSession.activeSession = false
        NowPlayingWidget.clearSession(app)

        // Delayed artwork arrives after logout.
        releaseArt.complete(staleArt)
        assertTrue(artCompleted.await(5, TimeUnit.SECONDS))
        awaitIoIdle()

        // Launcher recreates widget (onUpdate) after logout.
        NowPlayingWidget().onUpdate(app, manager, intArrayOf(widgetId))

        assertNull("Delayed artwork after logout must be discarded", NowPlayingWidget.currentCoverForTest())
        assertEquals(app.getString(R.string.app_name), renderedTitle(widgetId))
        assertEquals("", renderedArtist(widgetId))
        assertFalse(NowPlayingWidget.currentShownForTest().hasActiveSession)
        val shownBmp = renderedCoverBitmap(widgetId)
        assertTrue("Widget must not render stale account artwork", shownBmp !== staleArt)
    }

    @Test
    fun tcBug037b_staleSessionShowIsRejectedAndVerifiedNewSessionRebindsCleanly() {
        val widgetId = attachWidget()
        val stampA = fakeSession.currentStamp()
        val artB = solidBitmap(Color.GREEN)
        NowPlayingWidget.artworkLoader = NowPlayingWidget.ArtworkLoader { _, _ -> artB }

        NowPlayingWidget.show(app, "Account A Song", "Artist A", "https://example.test/a.jpg", playing = true, sessionStamp = stampA)
        awaitIoIdle()

        // Session changes to Guest (generation advances, no active playback yet).
        fakeSession.accountGen++
        fakeSession.playerGen++
        fakeSession.guestMode = true
        fakeSession.activeSession = false
        NowPlayingWidget.clearSession(app)

        // Late show from retired Account A stamp must be ignored.
        NowPlayingWidget.show(app, "Account A Song", "Artist A", "https://example.test/a.jpg", playing = true, sessionStamp = stampA)
        awaitIoIdle()
        assertFalse(NowPlayingWidget.currentShownForTest().hasActiveSession)
        assertEquals(app.getString(R.string.app_name), renderedTitle(widgetId))

        // Unverified show while guest has not started playback must also be rejected.
        NowPlayingWidget.show(app, "Ghost Track", "Ghost Artist", "https://example.test/ghost.jpg", playing = false)
        assertFalse(NowPlayingWidget.currentShownForTest().hasActiveSession)
        assertEquals(app.getString(R.string.app_name), renderedTitle(widgetId))

        // Now Guest starts real local playback -> verified session rebinds cleanly.
        fakeSession.activeSession = true
        NowPlayingWidget.show(app, "Local Track B", "Local Artist B", "https://example.test/b.jpg", playing = true)
        awaitIoIdle()

        assertTrue(NowPlayingWidget.currentShownForTest().hasActiveSession)
        assertEquals("Local Track B", renderedTitle(widgetId))
        assertEquals("Local Artist B", renderedArtist(widgetId))
        assertEquals(artB, NowPlayingWidget.currentCoverForTest())
        assertNotNull(renderedCoverBitmap(widgetId))
    }

    @Test
    fun tcBug037b_silentGenerationChangeDetectedOnUpdateWithoutExplicitClear() {
        val widgetId = attachWidget()
        NowPlayingWidget.show(app, "Track A", "Artist A", null, playing = false)
        assertEquals("Track A", renderedTitle(widgetId))

        // Generation changes externally without calling clearSession directly.
        fakeSession.accountGen++
        NowPlayingWidget().onUpdate(app, manager, intArrayOf(widgetId))

        assertFalse(NowPlayingWidget.currentShownForTest().hasActiveSession)
        assertEquals(app.getString(R.string.app_name), renderedTitle(widgetId))
        assertEquals("", renderedArtist(widgetId))
    }

    @Test
    fun tcBug037b_songPlayerHasActiveWidgetSessionRespectsLoggedOutAndGuestStates() {
        // Default: not logged in, not guest -> false.
        assertFalse(SongPlayer.hasActiveWidgetSession(app))

        // Guest mode with no active local playback -> false.
        GuestSession.set(app, true)
        assertFalse(SongPlayer.hasActiveWidgetSession(app))

        // LoggedIn pref true, but no track/playback state in SongPlayer (cold start) -> false.
        GuestSession.set(app, false)
        app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).edit().putBoolean("LoggedIn", true).commit()
        assertFalse(SongPlayer.hasActiveWidgetSession(app))
    }
}
