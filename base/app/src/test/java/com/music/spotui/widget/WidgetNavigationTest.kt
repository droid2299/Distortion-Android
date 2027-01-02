package com.music.spotui.widget

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import app.myspoti.MainActivity
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.navigation.Routes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/**
 * TC-BUG-039A & TC-BUG-039B verification suite for BUG-039 (widget deep-link navigation):
 * - Pending widget routes are acknowledged ONLY AFTER navigation commits.
 * - Cold launch across all 4 Quick Vibe tiles during onboarding, across rotation, and with
 *   the full player sheet expanded reaches each destination once with launchSingleTop.
 * - Invalid routes are rejected safely without clearing valid pending state.
 * - Rapid Moods -> Wrapped before host readiness delivers only Wrapped once ready, and Back
 *   returns safely to Home.
 * - Transient navigation failures preserve pending requests for retry, while permanent errors
 *   consume the matching request with explicit user feedback.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-port-xhdpi", application = Application::class)
class WidgetNavigationTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        WidgetRoutes.resetForTest()
        PlayerSheet.close()
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        WidgetRoutes.resetForTest()
        PlayerSheet.close()
        ShadowToast.reset()
    }

    @Composable
    private fun TestWidgetNavHost(
        navController: NavHostController,
        routes: List<String> = ALL_TILE_ROUTES,
    ) {
        NavHost(navController = navController, startDestination = Routes.Home.route) {
            composable(Routes.Home.route) { Text("home") }
            routes.forEach { route ->
                composable(route) { Text("screen:$route") }
            }
        }
    }

    @Test
    fun tcBug039A_coldLaunchFourTilesDuringOnboardingAndRotateReachesEachDestinationOnce() {
        var inOnboarding by mutableStateOf(true)
        var rotationTick by mutableIntStateOf(0)
        var activeNav: NavHostController? = null
        val navigations = mutableListOf<String>()

        rule.setContent {
            // Read rotationTick so simulated rotation recomposes the tree cleanly.
            val currentRotation = rotationTick
            if (inOnboarding) {
                Text("onboarding:$currentRotation")
            } else {
                val nav = rememberNavController()
                activeNav = nav
                WidgetNavigationEffect(
                    navController = nav,
                    hostReady = true,
                    navigateAction = { controller, route ->
                        navigations += route
                        controller.navigate(route) { launchSingleTop = true }
                    },
                )
                TestWidgetNavHost(navController = nav)
            }
        }

        for (tileRoute in ALL_TILE_ROUTES) {
            inOnboarding = true
            navigations.clear()
            rule.waitForIdle()

            // Cold-launch widget tile while user is still in onboarding.
            val tileIntent = QuickVibeWidget.buildRouteIntent(context, tileRoute)!!
            val outcome = WidgetRoutes.handleIntent(tileIntent)
            assertTrue(outcome is WidgetIntentOutcome.Dispatched)
            val req = (outcome as WidgetIntentOutcome.Dispatched).request
            assertEquals(tileRoute, WidgetRoutes.pendingRequest.value?.route)

            // Rotate during onboarding and ensure re-inspecting the same Intent never duplicates or drops it.
            rotationTick++
            rule.waitForIdle()
            assertTrue(WidgetRoutes.handleIntent(tileIntent) is WidgetIntentOutcome.IgnoredDuplicate)
            assertEquals(req.id, WidgetRoutes.pendingRequest.value?.id)
            assertTrue(navigations.isEmpty())

            // Complete onboarding -> navigation host enters composition and attaches graph.
            inOnboarding = false
            rule.waitForIdle()

            assertEquals(listOf(tileRoute), navigations)
            assertEquals(tileRoute, activeNav!!.currentBackStackEntry?.destination?.route)
            assertNull("Pending request must be acknowledged after navigation commits", WidgetRoutes.pendingRequest.value)

            // Rotate after navigation succeeded -> must NOT re-navigate or duplicate back stack.
            rotationTick++
            rule.waitForIdle()
            assertEquals(listOf(tileRoute), navigations)
            assertEquals(tileRoute, activeNav!!.currentBackStackEntry?.destination?.route)

            // Back returns safely to Home.
            rule.runOnIdle {
                assertTrue(activeNav!!.popBackStack())
            }
            rule.waitForIdle()
            assertEquals(Routes.Home.route, activeNav!!.currentBackStackEntry?.destination?.route)
        }
    }

    @Test
    fun tcBug039A_expandedPlayerClosesAndReachesAllFourTilesOnceWithSingleTop() {
        var activeNav: NavHostController? = null
        val navigations = mutableListOf<String>()

        rule.setContent {
            val nav = rememberNavController()
            activeNav = nav
            WidgetNavigationEffect(
                navController = nav,
                hostReady = true,
                navigateAction = { controller, route ->
                    navigations += route
                    controller.navigate(route) { launchSingleTop = true }
                },
            )
            TestWidgetNavHost(navController = nav)
        }
        rule.waitForIdle()

        for (tileRoute in ALL_TILE_ROUTES) {
            navigations.clear()
            PlayerSheet.show()
            assertTrue(PlayerSheet.open.value)

            // Launch tile while full player sheet is expanded.
            val intent = QuickVibeWidget.buildRouteIntent(context, tileRoute)!!
            assertTrue(WidgetRoutes.handleIntent(intent) is WidgetIntentOutcome.Dispatched)
            rule.waitForIdle()

            assertEquals(listOf(tileRoute), navigations)
            assertEquals(tileRoute, activeNav!!.currentBackStackEntry?.destination?.route)
            assertFalse("Expanded player sheet must close on widget navigation", PlayerSheet.open.value)
            assertNull(WidgetRoutes.pendingRequest.value)

            // Expand player again while ALREADY on tileRoute and tap the SAME tile again:
            // launchSingleTop must reuse top destination, close player, and not duplicate stack.
            PlayerSheet.show()
            val repeatIntent = QuickVibeWidget.buildRouteIntent(context, tileRoute)!!
            assertTrue(WidgetRoutes.handleIntent(repeatIntent) is WidgetIntentOutcome.Dispatched)
            rule.waitForIdle()

            assertEquals(listOf(tileRoute, tileRoute), navigations)
            assertEquals(tileRoute, activeNav!!.currentBackStackEntry?.destination?.route)
            assertFalse("Expanded player must close even when singleTop reuses top destination", PlayerSheet.open.value)
            assertNull(WidgetRoutes.pendingRequest.value)

            // One Back press pops directly to Home (proving launchSingleTop prevented duplicate stacking).
            rule.runOnIdle {
                assertTrue(activeNav!!.popBackStack())
            }
            rule.waitForIdle()
            assertEquals(Routes.Home.route, activeNav!!.currentBackStackEntry?.destination?.route)
        }
    }

    @Test
    fun tcBug039A_hostNotReadyOverlayDefersNavigationUntilHostBecomesReady() {
        var hostReady by mutableStateOf(false)
        var activeNav: NavHostController? = null

        rule.setContent {
            val nav = rememberNavController()
            activeNav = nav
            WidgetNavigationEffect(navController = nav, hostReady = hostReady)
            TestWidgetNavHost(navController = nav)
        }
        rule.waitForIdle()

        PlayerSheet.show()
        val req = WidgetRoutes.dispatchRequest(Routes.AiDj.route)!!
        rule.waitForIdle()

        // While hostReady is false (e.g. login overlay or PiP), request is preserved and player untouched.
        assertEquals(req.id, WidgetRoutes.pendingRequest.value?.id)
        assertEquals(Routes.Home.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertTrue(PlayerSheet.open.value)

        // Once hostReady flips true, navigation executes once, closes player, and acknowledges.
        hostReady = true
        rule.waitForIdle()

        assertEquals(Routes.AiDj.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertFalse(PlayerSheet.open.value)
        assertNull(WidgetRoutes.pendingRequest.value)
    }

    @Test
    fun tcBug039B_rapidMoodsThenWrappedAndInvalidRouteBeforeHostReadyLatestWinsAndBackReturnsSafely() {
        var attachNavHost by mutableStateOf(false)
        var hostReady by mutableStateOf(false)
        var activeNav: NavHostController? = null
        val navigations = mutableListOf<String>()

        rule.setContent {
            val nav = rememberNavController()
            activeNav = nav
            WidgetNavigationEffect(
                navController = nav,
                hostReady = hostReady,
                navigateAction = { controller, route ->
                    navigations += route
                    controller.navigate(route) { launchSingleTop = true }
                },
            )
            if (attachNavHost) {
                TestWidgetNavHost(navController = nav)
            }
        }
        rule.waitForIdle()

        // Rapid Moods -> Wrapped while host is not ready and NavHost graph is not attached yet.
        val moodsOutcome = WidgetRoutes.handleIntent(QuickVibeWidget.buildRouteIntent(context, Routes.Moods.route)!!)
        assertTrue(moodsOutcome is WidgetIntentOutcome.Dispatched)
        val wrappedOutcome = WidgetRoutes.handleIntent(QuickVibeWidget.buildRouteIntent(context, Routes.Wrapped.route)!!)
        assertTrue(wrappedOutcome is WidgetIntentOutcome.Dispatched)

        // Invalid route arrives before host is ready -> rejected safely without clearing Wrapped!
        val invalidIntent = Intent(context, MainActivity::class.java).apply {
            action = WidgetRoutes.ACTION_WIDGET_NAVIGATE
            putExtra(WidgetRoutes.EXTRA_WIDGET_ROUTE, "https://evil.example/steal")
        }
        assertTrue(WidgetRoutes.handleIntent(invalidIntent) is WidgetIntentOutcome.RejectedInvalid)
        assertEquals(Routes.Wrapped.route, WidgetRoutes.pendingRequest.value?.route)
        assertTrue("No navigation may occur before host & graph are ready", navigations.isEmpty())

        // Attach graph while hostReady is still false -> still deferred.
        attachNavHost = true
        rule.waitForIdle()
        assertEquals(Routes.Wrapped.route, WidgetRoutes.pendingRequest.value?.route)
        assertTrue(navigations.isEmpty())

        // Host becomes ready -> ONLY Wrapped is navigated to (Moods never visited).
        hostReady = true
        rule.waitForIdle()

        assertEquals(listOf(Routes.Wrapped.route), navigations)
        assertEquals(Routes.Wrapped.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertNull(WidgetRoutes.pendingRequest.value)

        // Back returns safely to Home (not Moods).
        rule.runOnIdle {
            assertTrue(activeNav!!.popBackStack())
        }
        rule.waitForIdle()
        assertEquals(Routes.Home.route, activeNav!!.currentBackStackEntry?.destination?.route)
    }

    @Test
    fun tcBug039B_transientNavigationFailurePreservesPendingRequestAndRetriesSuccessfully() {
        var activeNav: NavHostController? = null
        var graphAttached by mutableStateOf(false)
        val feedback = mutableListOf<String>()

        rule.setContent {
            val nav = rememberNavController()
            activeNav = nav
            if (graphAttached) {
                TestWidgetNavHost(navController = nav)
            }
        }
        rule.waitForIdle()

        PlayerSheet.show()
        val request = WidgetRoutes.dispatchRequest(Routes.Moods.route)!!

        // 1) Graph not attached yet -> Deferred without consuming or showing error feedback.
        val beforeGraph = attemptWidgetNavigation(
            request = request,
            navController = activeNav!!,
            hostReady = true,
            onPermanentError = { _, _ -> feedback += "error" },
        )
        assertTrue(beforeGraph is WidgetNavigationResult.Deferred)
        assertEquals(request.id, WidgetRoutes.pendingRequest.value?.id)
        assertTrue(PlayerSheet.open.value)
        assertTrue(feedback.isEmpty())

        // Attach graph so NavController is initialized.
        graphAttached = true
        rule.waitForIdle()

        // 2) Transient IllegalStateException during navigate -> Deferred, preserves request for retry.
        val transientFailure = attemptWidgetNavigation(
            request = request,
            navController = activeNav!!,
            hostReady = true,
            navigateAction = { _, _ -> throw IllegalStateException("NavHost temporarily detached") },
            onPermanentError = { _, _ -> feedback += "error" },
        )
        assertTrue(transientFailure is WidgetNavigationResult.Deferred)
        assertEquals(request.id, WidgetRoutes.pendingRequest.value?.id)
        assertTrue(PlayerSheet.open.value)
        assertTrue(feedback.isEmpty())

        // 3) Retry succeeds -> destination committed, PlayerSheet closed, request acknowledged.
        val recovered = rule.runOnIdle {
            attemptWidgetNavigation(
                request = request,
                navController = activeNav!!,
                hostReady = true,
                onPermanentError = { _, _ -> feedback += "error" },
            )
        }
        rule.waitForIdle()
        assertTrue(recovered is WidgetNavigationResult.Navigated)
        assertEquals(Routes.Moods.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertFalse(PlayerSheet.open.value)
        assertNull(WidgetRoutes.pendingRequest.value)
        assertTrue(feedback.isEmpty())
    }

    @Test
    fun tcBug039B_permanentNavigationErrorConsumesRequestAndSurfacesExplicitUserFeedback() {
        var activeNav: NavHostController? = null

        rule.setContent {
            val nav = rememberNavController()
            activeNav = nav
            // Graph intentionally omits Routes.Equalizer.route to simulate permanent destination-missing error.
            WidgetNavigationEffect(navController = nav, hostReady = true)
            TestWidgetNavHost(
                navController = nav,
                routes = listOf(Routes.AiDj.route, Routes.Moods.route, Routes.Wrapped.route),
            )
        }
        rule.waitForIdle()

        val request = WidgetRoutes.dispatchRequest(Routes.Equalizer.route)!!
        assertNotNull(request)
        rule.waitForIdle()

        // Permanent error must consume the matching request, stay safely on Home, and show explicit user feedback.
        assertNull("Permanent error must consume pending request to avoid retry loops", WidgetRoutes.pendingRequest.value)
        assertEquals(Routes.Home.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertEquals(
            context.getString(R.string.widget_route_unavailable),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun tcBug039B_widgetEffectAutoRetriesTransientErrorAndConsumesRuntimePermanentErrorWithFeedback() {
        var activeNav: NavHostController? = null
        var attempts = 0
        var failMode = "transient_once"
        val feedback = mutableListOf<String>()

        rule.setContent {
            val nav = rememberNavController()
            activeNav = nav
            WidgetNavigationEffect(
                navController = nav,
                hostReady = true,
                navigateAction = { controller, route ->
                    attempts++
                    when {
                        failMode == "transient_once" && attempts == 1 ->
                            throw IllegalStateException("Transient frame race")
                        failMode == "permanent" ->
                            throw IllegalArgumentException("Malformed destination arguments")
                        else -> controller.navigate(route) { launchSingleTop = true }
                    }
                },
                onFeedback = { feedback += it },
            )
            TestWidgetNavHost(navController = nav)
        }
        rule.waitForIdle()

        // Transient failure on attempt #1 must self-recover on attempt #2 without error feedback.
        WidgetRoutes.dispatchRequest(Routes.Moods.route)!!
        rule.waitForIdle()
        assertEquals(2, attempts)
        assertEquals(Routes.Moods.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertNull(WidgetRoutes.pendingRequest.value)
        assertTrue(feedback.isEmpty())

        // Permanent IllegalArgumentException from navigateAction must consume request and emit explicit feedback.
        failMode = "permanent"
        WidgetRoutes.dispatchRequest(Routes.Wrapped.route)!!
        rule.waitForIdle()
        assertNull(WidgetRoutes.pendingRequest.value)
        assertEquals(Routes.Moods.route, activeNav!!.currentBackStackEntry?.destination?.route)
        assertEquals(listOf(context.getString(R.string.widget_route_unavailable)), feedback)
    }

    @Test
    fun tcBug039B_staleAcknowledgeDuplicateTokenAndSessionClearPreventSessionBleed() {
        val first = WidgetRoutes.dispatchRequest(Routes.Moods.route, intentToken = "session-a-1")!!
        val second = WidgetRoutes.dispatchRequest(Routes.Moods.route, intentToken = "session-a-2")!!
        assertTrue(second.id > first.id)

        // Acknowledging the older request ID must NOT consume the newer request (even for the same route!).
        assertFalse(WidgetRoutes.acknowledge(first.id))
        assertEquals(second.id, WidgetRoutes.pendingRequest.value?.id)

        // Replaying the superseded intent token must be ignored.
        assertNull(WidgetRoutes.dispatchRequest(Routes.Moods.route, intentToken = "session-a-1"))
        assertEquals(second.id, WidgetRoutes.pendingRequest.value?.id)

        // Clearing by mismatched token must not drop the active token's request.
        assertFalse(WidgetRoutes.clearForIntentToken("other-token"))
        assertEquals(second.id, WidgetRoutes.pendingRequest.value?.id)

        // Logout / account switch clear() prevents session bleed and blocks replay of that token.
        WidgetRoutes.clear()
        assertNull(WidgetRoutes.pendingRequest.value)
        assertNull(WidgetRoutes.dispatchRequest(Routes.Moods.route, intentToken = "session-a-2"))
    }

    private companion object {
        val ALL_TILE_ROUTES = listOf(
            Routes.AiDj.route,
            Routes.Moods.route,
            Routes.Wrapped.route,
            Routes.Equalizer.route,
        )
    }
}
