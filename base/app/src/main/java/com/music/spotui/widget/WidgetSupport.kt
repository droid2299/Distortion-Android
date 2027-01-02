package com.music.spotui.widget

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** A uniquely identified, intent-scoped pending widget navigation request. */
data class WidgetRouteRequest(
    val id: Long,
    val route: String,
    val intentToken: String,
)

/** Outcome of inspecting an incoming [Intent] for a widget deep-link route. */
sealed class WidgetIntentOutcome {
    /** Intent does not carry a widget deep link. */
    data object NotWidgetIntent : WidgetIntentOutcome()

    /** Widget intent was already handled, launched from recents history, or duplicated. */
    data class IgnoredDuplicate(val reason: String) : WidgetIntentOutcome()

    /** Widget route failed allowlist validation; valid pending state is preserved. */
    data class RejectedInvalid(val rawRoute: String?) : WidgetIntentOutcome()

    /** Allowlisted widget route dispatched with a unique request ID and active intent token. */
    data class Dispatched(val request: WidgetRouteRequest) : WidgetIntentOutcome()
}

/** Outcome of attempting to deliver a [WidgetRouteRequest] to an active navigation host. */
sealed class WidgetNavigationResult {
    /** Destination reached and committed with launchSingleTop; matching request acknowledged. */
    data class Navigated(val request: WidgetRouteRequest) : WidgetNavigationResult()

    /** Host or NavGraph is not ready (or transient state error occurred); request preserved for retry. */
    data class Deferred(val request: WidgetRouteRequest, val reason: String) : WidgetNavigationResult()

    /** Permanent failure (destination missing or invalid route); matching request consumed with feedback. */
    data class PermanentFailure(
        val request: WidgetRouteRequest,
        val reason: String,
        val cause: Throwable? = null,
    ) : WidgetNavigationResult()
}

/**
 * Allowlisted in-app deep-link router for Distortion home screen widgets.
 * Works identically in both Signed-In ([com.music.spotui.App]) and Guest ([com.music.spotui.ui.screens.GuestScreen]) modes.
 *
 * Requests are NOT consumed until navigation succeeds (or fails permanently with user feedback),
 * and each request carries a unique monotonic [WidgetRouteRequest.id] scoped to an active
 * [WidgetRouteRequest.intentToken] so duplicate or stale deliveries cannot re-navigate.
 */
object WidgetRoutes {
    const val EXTRA_WIDGET_ROUTE = "app.distortion.music.WIDGET_ROUTE"
    const val EXTRA_WIDGET_INTENT_TOKEN = "app.distortion.music.WIDGET_INTENT_TOKEN"
    internal const val EXTRA_WIDGET_HANDLED = "app.distortion.music.WIDGET_ROUTE_HANDLED"
    const val ACTION_WIDGET_NAVIGATE = "app.distortion.music.ACTION_WIDGET_NAVIGATE"

    private const val WIDGET_URI_SCHEME = "distortion-widget"
    private const val WIDGET_URI_HOST = "route"
    private const val MAX_HANDLED_TOKENS = 64

    private val ALLOWED: Set<String> = setOf(
        Routes.AiDj.route,
        Routes.Moods.route,
        Routes.Wrapped.route,
        Routes.Equalizer.route,
        Routes.VibeFlow.route,
        Routes.LocalFiles.route,
        Routes.Search.route,
    )

    private val lock = Any()
    private val requestSeq = AtomicLong(0L)
    private val tokenSeq = AtomicLong(0L)
    private val handledTokens = ArrayDeque<String>()
    private val handledTokenSet = HashSet<String>()

    private val _pendingRequest = MutableStateFlow<WidgetRouteRequest?>(null)
    val pendingRequest: StateFlow<WidgetRouteRequest?> = _pendingRequest.asStateFlow()

    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending.asStateFlow()

    /** Generates a unique intent token for scoping one widget launch / intent delivery. */
    fun newIntentToken(): String = "widget-intent-${tokenSeq.incrementAndGet()}"

    /** Returns the route only if it is in the strict allowlist; null otherwise. */
    fun sanitize(raw: String?): String? {
        val candidate = raw?.trim().orEmpty()
        return candidate.takeIf { it in ALLOWED }
    }

    /** Builds a distinct, sanitized data URI for widget PendingIntent disambiguation. */
    fun intentUri(route: String): Uri? {
        val safe = sanitize(route) ?: return null
        return Uri.Builder()
            .scheme(WIDGET_URI_SCHEME)
            .authority(WIDGET_URI_HOST)
            .appendPath(safe)
            .build()
    }

    /** Extracts a sanitized allowlisted route from a widget URI, or null if malformed/disallowed. */
    fun routeFromUri(uri: Uri?): String? {
        if (uri == null) return null
        if (uri.scheme != WIDGET_URI_SCHEME || uri.authority != WIDGET_URI_HOST) return null
        val segments = uri.pathSegments
        if (segments.size != 1) return null
        return sanitize(segments.first())
    }

    /**
     * Enqueues a sanitized route for the active navigation host (Signed-In or Guest), scoped to
     * [intentToken] with a unique monotonic request ID.
     *
     * Invalid routes are rejected without clearing or mutating any existing valid request.
     * Already-handled intent tokens are ignored so stale/duplicate deliveries do not re-navigate.
     */
    fun dispatchRequest(raw: String?, intentToken: String = newIntentToken()): WidgetRouteRequest? {
        val safe = sanitize(raw) ?: return null
        val scopedToken = intentToken.trim().ifEmpty { newIntentToken() }
        synchronized(lock) {
            if (scopedToken in handledTokenSet) return null
            val current = _pendingRequest.value
            if (current != null && current.intentToken == scopedToken && current.route == safe) {
                return current
            }
            if (current != null && current.intentToken != scopedToken) {
                recordHandledTokenLocked(current.intentToken)
            }
            val request = WidgetRouteRequest(
                id = requestSeq.incrementAndGet(),
                route = safe,
                intentToken = scopedToken,
            )
            _pendingRequest.value = request
            _pending.value = safe
            return request
        }
    }

    /** Enqueues a sanitized route for the active navigation host; returns true iff accepted. */
    fun dispatch(raw: String?, intentToken: String = newIntentToken()): Boolean =
        dispatchRequest(raw, intentToken) != null

    /**
     * Inspects an incoming Activity [Intent] for a widget deep-link route.
     *
     * - Ignores history re-launches ([Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]) and
     *   already-handled intents.
     * - Rejects non-allowlisted routes safely without clearing any valid pending request.
     * - Marks handled widget intents and strips [EXTRA_WIDGET_ROUTE] so recreation/replay
     *   cannot trigger duplicate navigation.
     */
    fun handleIntent(intent: Intent?): WidgetIntentOutcome {
        intent ?: return WidgetIntentOutcome.NotWidgetIntent
        val hasRouteExtra = intent.hasExtra(EXTRA_WIDGET_ROUTE)
        val isWidgetAction = intent.action == ACTION_WIDGET_NAVIGATE
        val hasWidgetUri = intent.data?.let {
            it.scheme == WIDGET_URI_SCHEME && it.authority == WIDGET_URI_HOST
        } == true
        if (!hasRouteExtra && !isWidgetAction && !hasWidgetUri) {
            return WidgetIntentOutcome.NotWidgetIntent
        }
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            intent.removeExtra(EXTRA_WIDGET_ROUTE)
            intent.putExtra(EXTRA_WIDGET_HANDLED, true)
            return WidgetIntentOutcome.IgnoredDuplicate("launched_from_history")
        }
        if (intent.getBooleanExtra(EXTRA_WIDGET_HANDLED, false)) {
            return WidgetIntentOutcome.IgnoredDuplicate("already_handled")
        }
        val extraRoute = if (hasRouteExtra) intent.getStringExtra(EXTRA_WIDGET_ROUTE) else null
        val uriRoute = if (hasWidgetUri) intent.data?.pathSegments?.singleOrNull() else null
        val rawRoute = if (hasRouteExtra) extraRoute else uriRoute
        intent.removeExtra(EXTRA_WIDGET_ROUTE)
        intent.putExtra(EXTRA_WIDGET_HANDLED, true)

        val safeRoute = sanitize(rawRoute) ?: return WidgetIntentOutcome.RejectedInvalid(rawRoute)
        if (hasRouteExtra && hasWidgetUri && sanitize(uriRoute) != safeRoute) {
            return WidgetIntentOutcome.RejectedInvalid(rawRoute)
        }
        val explicitToken = intent.getStringExtra(EXTRA_WIDGET_INTENT_TOKEN)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val token = explicitToken ?: newIntentToken()
        val request = dispatchRequest(safeRoute, intentToken = token)
            ?: return WidgetIntentOutcome.IgnoredDuplicate("duplicate_intent_token")
        return WidgetIntentOutcome.Dispatched(request)
    }

    /**
     * Acknowledges and consumes the pending request ONLY if its ID matches [requestId].
     * Call ONLY after navigation succeeds or after handling a permanent navigation error.
     */
    fun acknowledge(requestId: Long): Boolean {
        synchronized(lock) {
            val current = _pendingRequest.value ?: return false
            if (current.id != requestId) return false
            recordHandledTokenLocked(current.intentToken)
            _pendingRequest.value = null
            _pending.value = null
            return true
        }
    }

    /** Legacy route-based consume; prefer [acknowledge] with the matching request ID. */
    fun consume(route: String) {
        synchronized(lock) {
            val current = _pendingRequest.value ?: return
            if (current.route == route) {
                recordHandledTokenLocked(current.intentToken)
                _pendingRequest.value = null
                _pending.value = null
            }
        }
    }

    /** Clears a pending request only if it belongs to [intentToken]. */
    fun clearForIntentToken(intentToken: String): Boolean {
        synchronized(lock) {
            val current = _pendingRequest.value ?: return false
            if (current.intentToken != intentToken) return false
            recordHandledTokenLocked(current.intentToken)
            _pendingRequest.value = null
            _pending.value = null
            return true
        }
    }

    /** Invalidates any pending request (e.g., on logout or account switch to prevent session bleed). */
    fun clear() {
        synchronized(lock) {
            _pendingRequest.value?.let { recordHandledTokenLocked(it.intentToken) }
            _pendingRequest.value = null
            _pending.value = null
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            _pendingRequest.value = null
            _pending.value = null
            handledTokens.clear()
            handledTokenSet.clear()
        }
    }

    private fun recordHandledTokenLocked(token: String) {
        if (handledTokenSet.add(token)) {
            handledTokens.addLast(token)
            while (handledTokens.size > MAX_HANDLED_TOKENS) {
                val evicted = handledTokens.removeFirst()
                handledTokenSet.remove(evicted)
            }
        }
    }
}

/**
 * Attempts to navigate [navController] for [request] without consuming [request] until navigation
 * succeeds (or fails permanently).
 */
internal fun attemptWidgetNavigation(
    request: WidgetRouteRequest,
    navController: NavController,
    hostReady: Boolean = true,
    closePlayerSheet: () -> Unit = { PlayerSheet.close() },
    navigateAction: (NavController, String) -> Unit = { nav, route ->
        nav.navigate(route) { launchSingleTop = true }
    },
    onPermanentError: (WidgetRouteRequest, Throwable?) -> Unit = { _, _ -> },
): WidgetNavigationResult {
    if (!hostReady) {
        return WidgetNavigationResult.Deferred(request, "host_not_ready")
    }

    val safeRoute = WidgetRoutes.sanitize(request.route)
    if (safeRoute == null) {
        val error = IllegalArgumentException("Disallowed widget route: ${request.route}")
        WidgetRoutes.acknowledge(request.id)
        onPermanentError(request, error)
        return WidgetNavigationResult.PermanentFailure(request, "invalid_route", error)
    }

    val graph = runCatching { navController.graph }.getOrNull()
        ?: return WidgetNavigationResult.Deferred(request, "graph_not_attached")

    if (navController.currentBackStackEntry == null) {
        return WidgetNavigationResult.Deferred(request, "back_stack_not_ready")
    }

    if (graph.findNode(safeRoute) == null) {
        val error = IllegalArgumentException("Widget route '$safeRoute' is not present in the active graph")
        WidgetRoutes.acknowledge(request.id)
        onPermanentError(request, error)
        return WidgetNavigationResult.PermanentFailure(request, "destination_not_in_graph", error)
    }

    return try {
        navigateAction(navController, safeRoute)
        val landedRoute = navController.currentBackStackEntry?.destination?.route
        if (landedRoute == safeRoute) {
            closePlayerSheet()
            WidgetRoutes.acknowledge(request.id)
            WidgetNavigationResult.Navigated(request)
        } else {
            WidgetNavigationResult.Deferred(request, "destination_not_committed:$landedRoute")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        // Transient readiness or lifecycle error: keep pending request for retry once host settles.
        WidgetNavigationResult.Deferred(request, "transient_illegal_state")
    } catch (e: Throwable) {
        // Permanent navigation failure: consume matching request and surface explicit user feedback.
        WidgetRoutes.acknowledge(request.id)
        onPermanentError(request, e)
        WidgetNavigationResult.PermanentFailure(request, "navigation_error", e)
    }
}

/**
 * Shared Compose host consumer for [WidgetRoutes] used by both Signed-In ([com.music.spotui.App])
 * and Guest ([com.music.spotui.ui.screens.GuestScreen]) navigation hosts.
 */
@Composable
fun WidgetNavigationEffect(
    navController: NavController,
    hostReady: Boolean = true,
    closePlayerSheet: () -> Unit = { PlayerSheet.close() },
    navigateAction: (NavController, String) -> Unit = { nav, route ->
        nav.navigate(route) { launchSingleTop = true }
    },
    onFeedback: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val pendingRequest by WidgetRoutes.pendingRequest.collectAsState()
    val currentEntry by navController.currentBackStackEntryAsState()
    val graphReady = currentEntry != null
    var resumeTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(pendingRequest?.id, hostReady, graphReady, resumeTick) {
        val request = pendingRequest ?: return@LaunchedEffect
        val reportPermanentError: (WidgetRouteRequest, Throwable?) -> Unit = { failed, cause ->
            runCatching {
                app.myspoti.host.android.Logbook.log(
                    "widget navigation failed for ${failed.route}: ${cause?.message ?: "unavailable"}",
                )
            }
            val message = context.getString(R.string.widget_route_unavailable)
            if (onFeedback != null) {
                onFeedback(message)
            } else {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
        val firstAttempt = attemptWidgetNavigation(
            request = request,
            navController = navController,
            hostReady = hostReady,
            closePlayerSheet = closePlayerSheet,
            navigateAction = navigateAction,
            onPermanentError = reportPermanentError,
        )
        if (firstAttempt is WidgetNavigationResult.Deferred && hostReady && graphReady) {
            kotlinx.coroutines.yield()
            val latest = WidgetRoutes.pendingRequest.value
            if (latest != null && latest.id == request.id) {
                attemptWidgetNavigation(
                    request = latest,
                    navController = navController,
                    hostReady = hostReady,
                    closePlayerSheet = closePlayerSheet,
                    navigateAction = navigateAction,
                    onPermanentError = reportPermanentError,
                )
            }
        }
    }
}

/** Shared helpers for Material You Expressive home screen widgets. */
object WidgetSupport {
    @StringRes
    fun greetingResForHour(hourOfDay: Int): Int = when (hourOfDay) {
        in 5..11 -> R.string.widget_greeting_morning
        in 12..17 -> R.string.widget_greeting_afternoon
        in 18..22 -> R.string.widget_greeting_evening
        else -> R.string.widget_greeting_night
    }

    /** Clips square cover artwork into a soft Material 3 Expressive rounded-corner bitmap. */
    fun roundedBitmap(source: Bitmap, cornerRadiusPx: Float = 28f): Bitmap {
        val w = source.width.coerceAtLeast(1)
        val h = source.height.coerceAtLeast(1)
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, w, h)
        val rectF = RectF(rect)
        canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, rect, rect, paint)
        return output
    }
}
