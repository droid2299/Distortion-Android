package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.ListeningPersona
import com.music.spotui.data.ai.WrappedEngine
import com.music.spotui.data.ai.WrappedPeriod
import com.music.spotui.data.ai.WrappedRankItem
import com.music.spotui.data.ai.WrappedReport
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.ui.components.WrappedShareCard
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.TextStyle
import java.util.Locale

private const val WRAPPED_SLIDE_COUNT = 7

@Composable
internal fun ImmersiveWrappedScreen(
    navController: NavController,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var period by rememberSaveable { mutableStateOf(WrappedPeriod.MONTH) }
    var busy by remember { mutableStateOf(false) }
    val screenSessionGen = remember(period, isGuest) { com.music.spotui.di.SessionActions.generation }
    val screenAccountId = remember(period, isGuest) {
        com.music.spotui.data.api.ProfileCache.id?.trim()?.ifBlank { null }
    }
    var pendingReconcile by remember(period) {
        mutableStateOf<Pair<WrappedReport, com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation>?>(null)
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                busy = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun launchWrappedSave(r: WrappedReport) {
        if (busy || !lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        busy = true
        scope.launch {
            var navigated = false
            try {
                val title = "Distortion Wrapped · ${r.period.displayLabel}"
                if (!isGuest) {
                    val ids = r.topTracks.map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct()
                    if (ids.isNotEmpty()) {
                        when (val outcome = com.music.spotui.data.ai.LocalMixPlayback.saveIdsToSpotify(
                            scope = "wrapped:${r.period.name}",
                            name = title,
                            orderedIds = ids,
                            totalSourceCount = r.topTracks.size,
                            makePrivate = true,
                            sessionGeneration = screenSessionGen,
                            accountId = screenAccountId,
                        )) {
                            is com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.Saved -> {
                                if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                                    navigated = true
                                    navController.navigate(playlistRoute(outcome.uri.substringAfterLast(':'), title))
                                }
                                return@launch
                            }
                            com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.AlreadyInFlight -> return@launch
                            is com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.RetryableFailure -> {
                                Toast.makeText(context, R.string.ai_mix_save_retry_known, Toast.LENGTH_LONG).show()
                                return@launch
                            }
                            is com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation -> {
                                pendingReconcile = r to outcome
                                return@launch
                            }
                            com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.SessionChanged -> {
                                Toast.makeText(context, R.string.ai_mix_save_session_changed, Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            is com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.PreconditionFailure -> {
                                Toast.makeText(context, R.string.wrapped_save_failed, Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            com.music.spotui.data.ai.LocalMixPlayback.SpotifySaveOutcome.NoEligibleTracks -> Unit
                        }
                    }
                }
                val localId = saveWrappedAsLocalPlaylist(context, title, r.topTracks, isGuest = isGuest)
                if (localId != null) {
                    Toast.makeText(context, R.string.wrapped_saved_local, Toast.LENGTH_SHORT).show()
                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                        navigated = true
                        navController.navigate(localPlaylistRoute(localId))
                    }
                } else {
                    Toast.makeText(context, R.string.wrapped_save_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (!navigated) busy = false
            }
        }
    }

    pendingReconcile?.let { (r, pending) ->
        val scheme = MaterialTheme.colorScheme
        com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog(
            onDismissRequest = { pendingReconcile = null },
            title = { Text(stringResource(R.string.ai_mix_reconcile_title), color = scheme.onSurface) },
            text = { Text(stringResource(R.string.ai_mix_reconcile_body, pending.title), color = scheme.onSurfaceVariant) },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingReconcile = null }) {
                    Text(stringResource(R.string.ai_mix_reconcile_cancel), color = scheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pendingReconcile = null
                    if (com.music.spotui.data.ai.LocalMixPlayback.confirmAmbiguousCreateRetry(pending.draftKey)) {
                        launchWrappedSave(r)
                    } else {
                        Toast.makeText(context, R.string.ai_mix_save_session_changed, Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text(stringResource(R.string.ai_mix_reconcile_create_new), color = scheme.primary)
                }
            },
        )
    }

    val report by produceState<WrappedReport?>(null, period, isGuest) {
        value = null
        value = withContext(Dispatchers.Default) {
            WrappedEngine.computeForContext(context, period, isGuest)
        }
    }

    ImmersiveWrappedContent(
        report = report,
        period = period,
        busy = busy,
        onSelectPeriod = { period = it },
        onClose = { navController.popBackStack() },
        onPlayTrack = { track ->
            scope.launch {
                val ok = playWrappedTrack(context, track, isGuest)
                if (!ok) {
                    Toast.makeText(context, R.string.wrapped_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onShare = { r ->
            if (busy) return@ImmersiveWrappedContent
            busy = true
            scope.launch {
                try {
                    val ok = WrappedShareCard.share(context, r, context.getString(R.string.wrapped_title))
                    if (!ok) Toast.makeText(context, R.string.wrapped_share_failed, Toast.LENGTH_SHORT).show()
                } finally {
                    busy = false
                }
            }
        },
        onSavePlaylist = { r -> launchWrappedSave(r) },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveWrappedContent(
    report: WrappedReport?,
    period: WrappedPeriod,
    busy: Boolean,
    onSelectPeriod: (WrappedPeriod) -> Unit,
    onClose: () -> Unit,
    onPlayTrack: (WrappedRankItem) -> Unit,
    onShare: (WrappedReport) -> Unit,
    onSavePlaylist: (WrappedReport) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    val pagerState = rememberPagerState(pageCount = { WRAPPED_SLIDE_COUNT })
    val scope = rememberCoroutineScope()

    // Crisp Material You dynamic tonal canvas per slide — zero blurry gradients.
    val canvasColor by animateColorAsState(
        targetValue = when (pagerState.currentPage % 4) {
            0 -> scheme.surfaceContainerLowest
            1 -> scheme.surface
            2 -> scheme.surfaceContainerLow
            else -> scheme.surfaceContainerLowest
        },
        animationSpec = tween(350),
        label = "wrapped-canvas",
    )

    Box(Modifier.fillMaxSize().background(canvasColor)) {
        // Living, bouncing Material 3 Expressive geometric playground behind every slide.
        ExpressiveWrappedPlayground(
            page = pagerState.currentPage,
            reduceMotion = reduceMotion,
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Expressive story progress pills.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(WRAPPED_SLIDE_COUNT) { idx ->
                    val active = idx == pagerState.currentPage
                    val fill by animateFloatAsState(
                        targetValue = when {
                            report == null || report.totalListens == 0 -> if (idx == 0) 1f else 0f
                            idx <= pagerState.currentPage -> 1f
                            else -> 0f
                        },
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "storyBar",
                    )
                    val barHeight by animateDpAsState(
                        targetValue = if (active) 6.dp else 4.dp,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "storyBarH",
                    )
                    Box(
                        Modifier
                            .weight(if (active) 1.5f else 1f)
                            .height(barHeight)
                            .clip(CircleShape)
                            .background(scheme.surfaceContainerHighest),
                    ) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fill)
                                .clip(CircleShape)
                                .background(scheme.primary),
                        )
                    }
                }
            }

            // Period switcher with spring-morphing corners + expressive squircle Close button.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    WrappedPeriod.entries.forEach { candidate ->
                        val selected = candidate == period
                        val interaction = remember { MutableInteractionSource() }
                        val corner by animateDpAsState(
                            targetValue = if (selected) 14.dp else 24.dp,
                            animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                            label = "period-corner",
                        )
                        val bg by animateColorAsState(
                            targetValue = if (selected) scheme.primary else scheme.surfaceContainerHigh,
                            label = "period-bg",
                        )
                        val fg by animateColorAsState(
                            targetValue = if (selected) scheme.onPrimary else scheme.onSurface,
                            label = "period-fg",
                        )
                        Surface(
                            onClick = {
                                onSelectPeriod(candidate)
                                scope.launch { pagerState.scrollToPage(0) }
                            },
                            shape = RoundedCornerShape(corner),
                            color = bg,
                            interactionSource = interaction,
                            modifier = Modifier.expressivePress(interaction),
                        ) {
                            Text(
                                text = candidate.shortLabel,
                                color = fg,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                val closeInteraction = remember { MutableInteractionSource() }
                FilledTonalIconButton(
                    onClick = onClose,
                    shape = RoundedCornerShape(16.dp),
                    interactionSource = closeInteraction,
                    modifier = Modifier.size(44.dp).expressivePress(closeInteraction),
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.bottom_actions_close),
                    )
                }
            }

            when {
                report == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = scheme.primary)
                }
                report.totalListens == 0 -> WrappedEmptySlide(reduceMotion, Modifier.fillMaxSize())
                else -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    ) { page ->
                        val isVisible = pagerState.currentPage == page
                        when (page) {
                            0 -> WrappedIntroSlide(report, isVisible, reduceMotion)
                            1 -> WrappedTopArtistSlide(report, isVisible, reduceMotion)
                            2 -> WrappedTopTracksSlide(report, onPlayTrack)
                            3 -> WrappedClockSlide(report, reduceMotion)
                            4 -> WrappedAuraSlide(report, reduceMotion)
                            5 -> WrappedPersonaSlide(report, isVisible, reduceMotion)
                            else -> WrappedSummarySlide(report, busy, { onShare(report) }, { onSavePlaylist(report) })
                        }
                    }

                    // Bottom tap controls + privacy footer.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = scheme.surfaceContainerHigh.copy(alpha = 0.85f),
                        ) {
                            Text(
                                text = stringResource(R.string.wrapped_private_footer),
                                color = scheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        if (pagerState.currentPage < WRAPPED_SLIDE_COUNT - 1) {
                            val nextInteraction = remember { MutableInteractionSource() }
                            Surface(
                                onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
                                shape = CircleShape,
                                color = scheme.tertiaryContainer,
                                interactionSource = nextInteraction,
                                modifier = Modifier.expressivePress(nextInteraction),
                            ) {
                                Text(
                                    text = "${pagerState.currentPage + 1} / $WRAPPED_SLIDE_COUNT →",
                                    color = scheme.onTertiaryContainer,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Playful, crisp Material 3 Expressive background playground: 5 native `MaterialShapes` polygons
 * (no blurry gradients) that float, gently spin, bob out of phase, and spring-bounce to fresh
 * positions every time the user swipes to another slide.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveWrappedPlayground(
    page: Int,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val softBurst = MaterialShapes.SoftBurst.toShape()
    val clover = MaterialShapes.Clover4Leaf.toShape()
    val sunny = MaterialShapes.Sunny.toShape()
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    val gem = MaterialShapes.Gem.toShape()
    val arch = MaterialShapes.Arch.toShape()

    val infinite = rememberInfiniteTransition(label = "wrapped-playground")
    val slowSpin by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(26_000, easing = LinearEasing)),
        label = "spin-cw",
    )
    val counterSpin by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(20_000, easing = LinearEasing)),
        label = "spin-ccw",
    )
    val bobA by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = -14f,
        targetValue = 14f,
        animationSpec = infiniteRepeatable(tween(2800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "bob-a",
    )
    val bobB by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 16f,
        targetValue = -16f,
        animationSpec = infiniteRepeatable(tween(3400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "bob-b",
    )
    val pulse by if (reduceMotion) remember { mutableStateOf(1f) } else infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )

    // Spring-animated slide choreography: every swipe sends the shapes bouncing to playful spots.
    val bouncySpring = spring<Dp>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)
    val p = page % WRAPPED_SLIDE_COUNT

    val burstX by animateDpAsState(
        targetValue = listOf(220.dp, (-44).dp, 240.dp, 210.dp, (-36).dp, 230.dp, (-40).dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "burstX",
    )
    val burstY by animateDpAsState(
        targetValue = listOf(84.dp, 120.dp, 72.dp, 540.dp, 96.dp, 110.dp, 90.dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "burstY",
    )
    val cloverX by animateDpAsState(
        targetValue = listOf((-36).dp, 245.dp, (-42).dp, (-28).dp, 245.dp, (-38).dp, 238.dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "cloverX",
    )
    val cloverY by animateDpAsState(
        targetValue = listOf(520.dp, 460.dp, 560.dp, 110.dp, 520.dp, 500.dp, 530.dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "cloverY",
    )
    val sunnyX by animateDpAsState(
        targetValue = listOf(250.dp, 230.dp, 260.dp, 248.dp, (-30).dp, 250.dp, 240.dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "sunnyX",
    )
    val sunnyY by animateDpAsState(
        targetValue = listOf(610.dp, 100.dp, 480.dp, 96.dp, 590.dp, 600.dp, 130.dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "sunnyY",
    )
    val gemX by animateDpAsState(
        targetValue = listOf((-18).dp, 18.dp, 140.dp, 16.dp, 250.dp, 22.dp, (-22).dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "gemX",
    )
    val gemY by animateDpAsState(
        targetValue = listOf(180.dp, 630.dp, 640.dp, 630.dp, 160.dp, 175.dp, 610.dp)[p],
        animationSpec = if (reduceMotion) snap() else bouncySpring,
        label = "gemY",
    )

    BoxWithConstraints(modifier) {
        // 1. Big SoftBurst in tertiaryContainer
        Box(
            Modifier
                .offset(x = burstX, y = burstY)
                .size(210.dp)
                .graphicsLayer {
                    translationY = bobA
                    rotationZ = slowSpin
                    scaleX = pulse
                    scaleY = pulse
                }
                .clip(softBurst)
                .background(scheme.tertiaryContainer.copy(alpha = 0.55f)),
        )
        // 2. Bouncy Clover4Leaf in primaryContainer
        Box(
            Modifier
                .offset(x = cloverX, y = cloverY)
                .size(185.dp)
                .graphicsLayer {
                    translationY = bobB
                    rotationZ = counterSpin * 0.6f
                }
                .clip(clover)
                .background(scheme.primaryContainer.copy(alpha = 0.62f)),
        )
        // 3. Playful Sunny in secondaryContainer
        Box(
            Modifier
                .offset(x = sunnyX, y = sunnyY)
                .size(138.dp)
                .graphicsLayer {
                    translationY = -bobA * 0.8f
                    rotationZ = slowSpin * 1.4f
                }
                .clip(sunny)
                .background(scheme.secondaryContainer.copy(alpha = 0.72f)),
        )
        // 4. Crisp small bouncing Gem accent
        Box(
            Modifier
                .offset(x = gemX, y = gemY)
                .size(74.dp)
                .graphicsLayer {
                    translationY = bobB * 0.9f
                    rotationZ = counterSpin * 1.2f
                    scaleX = pulse
                    scaleY = pulse
                }
                .clip(if (p % 2 == 0) gem else arch)
                .background(scheme.primary.copy(alpha = 0.22f)),
        )
        // 5. Floating Cookie9Sided peek near bottom center
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .offset(x = if (p % 2 == 0) (-64).dp else 64.dp, y = 44.dp)
                .size(120.dp)
                .graphicsLayer {
                    translationY = bobA * 0.6f
                    rotationZ = slowSpin * 0.8f
                }
                .clip(cookie)
                .background(scheme.tertiary.copy(alpha = 0.16f)),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedEmptySlide(reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val sunny = MaterialShapes.Sunny.toShape()
    val infinite = rememberInfiniteTransition(label = "empty-spin")
    val spin by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing)),
        label = "empty-rot",
    )
    Column(
        modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(116.dp)
                .graphicsLayer { rotationZ = spin }
                .clip(sunny)
                .background(scheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = scheme.onPrimaryContainer,
                modifier = Modifier.size(48.dp).graphicsLayer { rotationZ = -spin },
            )
        }
        Spacer(Modifier.height(22.dp))
        Text(
            stringResource(R.string.wrapped_empty_title),
            color = scheme.onSurface,
            fontSize = 28.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.wrapped_empty_body),
            color = scheme.onSurfaceVariant,
            fontSize = 16.sp,
            lineHeight = 23.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedIntroSlide(
    report: WrappedReport,
    visible: Boolean,
    reduceMotion: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val cookie12 = MaterialShapes.Cookie12Sided.toShape()
    val cookie6 = MaterialShapes.Cookie6Sided.toShape()
    val clover = MaterialShapes.Clover4Leaf.toShape()
    val sunny = MaterialShapes.Sunny.toShape()

    var entered by remember { mutableStateOf(reduceMotion) }
    var boingCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(visible) { if (visible) entered = true }

    val heroScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.72f,
        animationSpec = if (reduceMotion) snap() else spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow),
        label = "intro-scale",
    )
    val tapBounce by animateFloatAsState(
        targetValue = if (boingCount % 2 == 1) 1.06f else 1f,
        animationSpec = if (reduceMotion) snap() else spring(Spring.DampingRatioHighBouncy, Spring.StiffnessMedium),
        label = "intro-tap",
    )
    val infinite = rememberInfiniteTransition(label = "intro-bob")
    val heroSpin by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(28_000, easing = LinearEasing)),
        label = "hero-spin",
    )
    val floatY by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = -7f,
        targetValue = 7f,
        animationSpec = infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "stat-float",
    )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker("${stringResource(R.string.wrapped_slide_intro_kicker)} · ${report.period.displayLabel.uppercase()}")
        Spacer(Modifier.height(18.dp))

        // Giant interactive bouncy Cookie12Sided medallion framing the minutes number!
        val medallionInteraction = remember { MutableInteractionSource() }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(228.dp)
                .graphicsLayer {
                    scaleX = heroScale * tapBounce
                    scaleY = heroScale * tapBounce
                }
                .expressivePress(medallionInteraction),
        ) {
            Surface(
                onClick = { boingCount++ },
                shape = cookie12,
                color = scheme.primaryContainer,
                interactionSource = medallionInteraction,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = heroSpin },
            ) {}
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "${report.totalMinutes}",
                    color = scheme.onPrimaryContainer,
                    fontSize = 76.sp,
                    lineHeight = 78.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-2).sp,
                )
                Text(
                    text = stringResource(R.string.wrapped_slide_minutes_label),
                    color = scheme.onPrimaryContainer.copy(alpha = 0.85f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Spacer(Modifier.height(26.dp))

        // 3 Sculptural, gently bobbing Material 3 Expressive stat shapes!
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            SculptedStatBadge(
                value = "${report.totalListens}",
                label = "Plays",
                shape = cookie6,
                container = scheme.secondaryContainer,
                content = scheme.onSecondaryContainer,
                bobOffsetPx = floatY,
                modifier = Modifier.weight(1f),
            )
            SculptedStatBadge(
                value = "${report.uniqueArtists}",
                label = "Artists",
                shape = clover,
                container = scheme.tertiaryContainer,
                content = scheme.onTertiaryContainer,
                bobOffsetPx = -floatY,
                modifier = Modifier.weight(1f),
            )
            SculptedStatBadge(
                value = "${report.activeDays}",
                label = "Days",
                shape = sunny,
                container = scheme.primaryContainer,
                content = scheme.onPrimaryContainer,
                bobOffsetPx = floatY * 0.8f,
                modifier = Modifier.weight(1f),
            )
        }

        if (report.longestDayStreak >= 2) {
            Spacer(Modifier.height(18.dp))
            ExpressiveInfoPill(Icons.Rounded.LocalFireDepartment, "${report.longestDayStreak}-day listening streak")
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedTopArtistSlide(
    report: WrappedReport,
    visible: Boolean,
    reduceMotion: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val artist = report.topArtists.firstOrNull()
    val cookie9 = MaterialShapes.Cookie9Sided.toShape()
    val softBurst = MaterialShapes.SoftBurst.toShape()
    val gem = MaterialShapes.Gem.toShape()

    var entered by remember { mutableStateOf(reduceMotion) }
    LaunchedEffect(visible) { if (visible) entered = true }
    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.72f,
        animationSpec = if (reduceMotion) snap() else spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow),
        label = "artist-scale",
    )
    val infinite = rememberInfiniteTransition(label = "artist-spin")
    val frameSpin by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(22_000, easing = LinearEasing)),
        label = "artist-frame-spin",
    )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_top_artist_kicker))
        Spacer(Modifier.height(22.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(258.dp).graphicsLayer { scaleX = scale; scaleY = scale },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = frameSpin }
                    .clip(softBurst)
                    .background(scheme.tertiaryContainer),
            )
            Box(
                Modifier
                    .size(214.dp)
                    .clip(cookie9)
                    .border(4.dp, scheme.surface, cookie9),
            ) {
                ImmersiveCover(
                    url = artist?.coverUri.orEmpty(),
                    modifier = Modifier.fillMaxSize(),
                    shape = cookie9,
                    border = false,
                )
            }
            Surface(
                shape = gem,
                color = scheme.primary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-6).dp, y = 8.dp)
                    .size(56.dp)
                    .border(3.dp, scheme.surface, gem),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("#1", color = scheme.onPrimary, fontSize = 18.sp, fontWeight = FontWeight.Black)
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = artist?.name ?: "—",
            color = scheme.onSurface,
            fontSize = 36.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.6).sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        if (artist != null) {
            Text(
                text = "${artist.count} plays · ${report.topArtistSharePercent}% of your listening",
                color = scheme.onSurfaceVariant,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
        report.topArtistBestTrack?.let { best ->
            Spacer(Modifier.height(16.dp))
            ExpressiveInfoPill(Icons.Rounded.Favorite, "Top track: $best")
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedTopTracksSlide(report: WrappedReport, onPlayTrack: (WrappedRankItem) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val rankShapes = listOf(
        MaterialShapes.Sunny.toShape(),
        MaterialShapes.Cookie6Sided.toShape(),
        MaterialShapes.Clover4Leaf.toShape(),
        MaterialShapes.Arch.toShape(),
        MaterialShapes.Gem.toShape(),
    )
    Column(
        Modifier.fillMaxSize().padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_top_tracks_kicker))
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.wrapped_slide_top_tracks_title),
            color = scheme.onSurface,
            fontSize = 32.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.5).sp,
        )
        Spacer(Modifier.height(18.dp))
        report.topTracks.forEachIndexed { idx, track ->
            val interaction = remember { MutableInteractionSource() }
            val cardBg = when (idx) {
                0 -> scheme.primaryContainer
                1 -> scheme.tertiaryContainer
                else -> scheme.surfaceContainerHigh
            }
            val cardFg = when (idx) {
                0 -> scheme.onPrimaryContainer
                1 -> scheme.onTertiaryContainer
                else -> scheme.onSurface
            }
            val badgeBg = if (idx == 0) scheme.primary else cardFg.copy(alpha = 0.14f)
            val badgeFg = if (idx == 0) scheme.onPrimary else cardFg
            val rankShape = rankShapes[idx % rankShapes.size]

            Surface(
                onClick = { onPlayTrack(track) },
                shape = RoundedCornerShape(if (idx == 0) 28.dp else 22.dp),
                color = cardBg,
                interactionSource = interaction,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .expressivePress(interaction),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(rankShape)
                            .background(badgeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${idx + 1}",
                            color = badgeFg,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Black,
                        )
                    }
                    ImmersiveCover(track.coverUri, Modifier.size(48.dp), shape = RoundedCornerShape(14.dp), border = false)
                    Column(Modifier.weight(1f)) {
                        Text(track.name, color = cardFg, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${track.subtitle} · ${track.count} plays",
                            color = cardFg.copy(alpha = 0.78f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.immersive_shell_play), tint = cardFg)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedClockSlide(report: WrappedReport, reduceMotion: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val maxHour = report.hourlyMinutes.maxOrNull()?.coerceAtLeast(1L) ?: 1L
    val dayLabel = report.peakDayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
    val peakShape = MaterialShapes.Cookie6Sided.toShape()

    Column(
        Modifier.fillMaxSize().padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_clock_kicker))
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.wrapped_slide_clock_title),
            color = scheme.onSurface,
            fontSize = 32.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.5).sp,
        )
        Spacer(Modifier.height(10.dp))
        ExpressiveInfoPill(
            Icons.Rounded.Schedule,
            "Peak: ${WrappedEngine.formatHour(report.peakHour)} · Top day: $dayLabel",
        )
        Spacer(Modifier.height(22.dp))
        // Crisp 24-hour tonal bar chart card
        Surface(
            shape = RoundedCornerShape(30.dp),
            color = scheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(144.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    report.hourlyMinutes.forEachIndexed { hour, mins ->
                        val targetFrac = (mins.toFloat() / maxHour.toFloat()).coerceIn(0.08f, 1f)
                        val frac by animateFloatAsState(
                            targetValue = targetFrac,
                            animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
                            label = "hr-$hour",
                        )
                        val isPeak = hour == report.peakHour
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(frac)
                                .clip(CircleShape)
                                .background(if (isPeak) scheme.primary else scheme.secondaryContainer),
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp, start = 4.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    listOf("12a", "6a", "12p", "6p", "11p").forEach { tick ->
                        Text(tick, color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        val dayLetters = listOf("M", "T", "W", "T", "F", "S", "S")
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            report.weekdayMinutes.forEachIndexed { idx, mins ->
                val isPeakDay = idx == report.peakDayOfWeek.value - 1
                Surface(
                    shape = if (isPeakDay) peakShape else RoundedCornerShape(18.dp),
                    color = if (isPeakDay) scheme.tertiaryContainer else scheme.surfaceContainerHigh,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(
                        Modifier.padding(vertical = if (isPeakDay) 14.dp else 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            dayLetters[idx],
                            color = if (isPeakDay) scheme.onTertiaryContainer else scheme.onSurface,
                            fontWeight = FontWeight.Black,
                        )
                        Text(
                            "${mins}m",
                            color = if (isPeakDay) scheme.onTertiaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedAuraSlide(report: WrappedReport, reduceMotion: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val aura = report.aura
    val verySunny = MaterialShapes.VerySunny.toShape()
    val flower = MaterialShapes.Flower.toShape()
    val cookie9 = MaterialShapes.Cookie9Sided.toShape()
    val clover = MaterialShapes.Clover4Leaf.toShape()
    val cookie6 = MaterialShapes.Cookie6Sided.toShape()
    val sunny = MaterialShapes.Sunny.toShape()

    val infinite = rememberInfiniteTransition(label = "aura-kinetic")
    val spinOuter by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing)),
        label = "aura-outer",
    )
    val spinMid by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(13_000, easing = LinearEasing)),
        label = "aura-mid",
    )
    val pulse by if (reduceMotion) remember { mutableStateOf(1f) } else infinite.animateFloat(
        initialValue = 0.93f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(tween(2000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "aura-pulse",
    )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_aura_kicker))
        Spacer(Modifier.height(20.dp))
        // Multi-layered kinetic Material 3 Expressive sculpture (replaces blurry mesh circle!)
        Box(Modifier.size(216.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = spinOuter
                        scaleX = pulse
                        scaleY = pulse
                    }
                    .clip(verySunny)
                    .background(scheme.tertiaryContainer),
            )
            Box(
                Modifier
                    .size(162.dp)
                    .graphicsLayer { rotationZ = spinMid }
                    .clip(flower)
                    .background(scheme.primaryContainer),
            )
            Box(
                Modifier
                    .size(104.dp)
                    .graphicsLayer { rotationZ = spinOuter * 0.6f }
                    .clip(cookie9)
                    .background(scheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(44.dp).graphicsLayer { rotationZ = -spinOuter * 0.6f },
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = aura.label,
            color = scheme.onSurface,
            fontSize = 34.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.5).sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = aura.description,
            color = scheme.onSurfaceVariant,
            fontSize = 16.sp,
            lineHeight = 23.sp,
            textAlign = TextAlign.Center,
        )
        if (aura.medianBpm != null || aura.avgEnergyPercent != null) {
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                aura.medianBpm?.let {
                    SculptedStatBadge("$it", "Median BPM", cookie6, scheme.secondaryContainer, scheme.onSecondaryContainer, 0f, Modifier.weight(1f))
                }
                aura.avgEnergyPercent?.let {
                    SculptedStatBadge("$it%", "Energy", clover, scheme.tertiaryContainer, scheme.onTertiaryContainer, 0f, Modifier.weight(1f))
                }
                aura.majorSharePercent?.let {
                    SculptedStatBadge("$it%", "Major Key", sunny, scheme.primaryContainer, scheme.onPrimaryContainer, 0f, Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedPersonaSlide(
    report: WrappedReport,
    visible: Boolean,
    reduceMotion: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val icon: ImageVector = when (report.persona) {
        ListeningPersona.NIGHT_OWL -> Icons.Rounded.NightsStay
        ListeningPersona.EARLY_BIRD -> Icons.Rounded.WbSunny
        ListeningPersona.LOYAL_DEVOTEE -> Icons.Rounded.Favorite
        ListeningPersona.EXPLORER -> Icons.Rounded.Explore
        ListeningPersona.MARATHONER -> Icons.Rounded.Timer
        ListeningPersona.RHYTHM_ARCHITECT -> Icons.Rounded.Schedule
    }
    val badgeShape: Shape = when (report.persona) {
        ListeningPersona.NIGHT_OWL -> MaterialShapes.Cookie9Sided.toShape()
        ListeningPersona.EARLY_BIRD -> MaterialShapes.Sunny.toShape()
        ListeningPersona.LOYAL_DEVOTEE -> MaterialShapes.Heart.toShape()
        ListeningPersona.EXPLORER -> MaterialShapes.SoftBurst.toShape()
        ListeningPersona.MARATHONER -> MaterialShapes.Gem.toShape()
        ListeningPersona.RHYTHM_ARCHITECT -> MaterialShapes.Flower.toShape()
    }

    var entered by remember { mutableStateOf(reduceMotion) }
    LaunchedEffect(visible) { if (visible) entered = true }
    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.65f,
        animationSpec = if (reduceMotion) snap() else spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow),
        label = "persona-pop",
    )
    val infinite = rememberInfiniteTransition(label = "persona-wiggle")
    val wiggle by if (reduceMotion) remember { mutableStateOf(0f) } else infinite.animateFloat(
        initialValue = -6f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(tween(2000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "persona-rot",
    )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_persona_kicker))
        Spacer(Modifier.height(22.dp))
        Box(
            Modifier
                .size(144.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    rotationZ = wiggle
                }
                .clip(badgeShape)
                .background(scheme.tertiaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = scheme.onTertiaryContainer,
                modifier = Modifier.size(62.dp),
            )
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = report.persona.title,
            color = scheme.onSurface,
            fontSize = 36.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.6).sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = report.personaSummary,
            color = scheme.onSurfaceVariant,
            fontSize = 17.sp,
            lineHeight = 24.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        val streakArtist = report.longestArtistStreakName
        if (!streakArtist.isNullOrBlank() && report.longestArtistStreakCount >= 2) {
            ExpressiveInfoPill(
                Icons.Rounded.LocalFireDepartment,
                "Longest streak: ${report.longestArtistStreakCount}× in a row of $streakArtist",
            )
            Spacer(Modifier.height(10.dp))
        }
        ExpressiveInfoPill(Icons.Rounded.Timer, "Avg session: ${report.avgSessionMinutes} min")
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WrappedSummarySlide(
    report: WrappedReport,
    busy: Boolean,
    onShare: () -> Unit,
    onSavePlaylist: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cookie = MaterialShapes.Cookie6Sided.toShape()
    val shareInteraction = remember { MutableInteractionSource() }
    val saveInteraction = remember { MutableInteractionSource() }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_summary_kicker))
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(34.dp),
            color = scheme.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(
                        Modifier
                            .size(72.dp)
                            .clip(cookie)
                            .border(3.dp, scheme.surface, cookie),
                    ) {
                        ImmersiveCover(
                            url = report.topArtists.firstOrNull()?.coverUri.orEmpty(),
                            modifier = Modifier.fillMaxSize(),
                            shape = cookie,
                            border = false,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${report.totalMinutes} minutes",
                            color = scheme.onPrimaryContainer,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = (-0.5).sp,
                        )
                        Text(
                            "${report.persona.title} · ${report.aura.label}",
                            color = scheme.onPrimaryContainer.copy(alpha = 0.82f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (report.topArtists.isNotEmpty()) {
                    Text(
                        "TOP ARTISTS",
                        color = scheme.onPrimaryContainer.copy(alpha = 0.68f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                    Text(
                        report.topArtists.take(3).mapIndexed { i, a -> "${i + 1}. ${a.name}" }.joinToString("  ·  "),
                        color = scheme.onPrimaryContainer,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (report.topTracks.isNotEmpty()) {
                    Text(
                        "TOP TRACKS",
                        color = scheme.onPrimaryContainer.copy(alpha = 0.68f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                    report.topTracks.take(3).forEachIndexed { i, t ->
                        Text(
                            "${i + 1}. ${t.name} — ${t.subtitle}",
                            color = scheme.onPrimaryContainer,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onShare,
            enabled = !busy,
            shape = CircleShape,
            interactionSource = shareInteraction,
            contentPadding = PaddingValues(vertical = 16.dp),
            modifier = Modifier.fillMaxWidth().height(54.dp).expressivePress(shareInteraction),
        ) {
            Icon(Icons.Rounded.Share, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.wrapped_share_card), fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        if (report.topTracks.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onSavePlaylist,
                enabled = !busy,
                shape = RoundedCornerShape(20.dp),
                interactionSource = saveInteraction,
                contentPadding = PaddingValues(vertical = 16.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp).expressivePress(saveInteraction),
            ) {
                Icon(Icons.Rounded.PlaylistAdd, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.wrapped_save_playlist), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun SlideKicker(text: String) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = scheme.secondaryContainer,
    ) {
        Text(
            text = text,
            color = scheme.onSecondaryContainer,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.2.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun SculptedStatBadge(
    value: String,
    label: String,
    shape: Shape,
    container: Color,
    content: Color,
    bobOffsetPx: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = shape,
        color = container,
        modifier = modifier
            .aspectRatio(1f)
            .graphicsLayer { translationY = bobOffsetPx },
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = value,
                color = content,
                fontSize = 26.sp,
                fontWeight = FontWeight.Black,
                maxLines = 1,
            )
            Text(
                text = label,
                color = content.copy(alpha = 0.8f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ExpressiveInfoPill(icon: ImageVector, text: String) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = scheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
            Text(text, color = scheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private suspend fun playWrappedTrack(
    context: android.content.Context,
    track: WrappedRankItem,
    isGuest: Boolean,
): Boolean {
    val isLocalCandidate = track.key.startsWith("local:") ||
        track.mediaUri.isNotBlank() ||
        track.mediaStoreId != null
    if (isLocalCandidate) {
        val found = withContext(Dispatchers.IO) {
            val hasPerm = LocalMusic.hasPermission(context)
            LocalPlaylists.init(context)
            val localTracks = buildList {
                if (hasPerm) {
                    runCatching { addAll(LocalMusic.tracks(context)) }
                }
                if (isGuest) addAll(GuestListening.recent.value)
                runCatching { addAll(OfflineStore.list().map(OfflineStore::toLocalTrack)) }
            }
            val ctx = com.music.spotui.data.local.TrackIdentity.ResolutionContext(
                localTracks = localTracks,
                playlistItems = LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest),
                hasAudioPermission = hasPerm,
            )
            com.music.spotui.data.local.TrackIdentity.resolveLocalTrack(
                key = track.key,
                mediaUri = track.mediaUri,
                mediaStoreId = track.mediaStoreId,
                spotifyTrackId = track.spotifyTrackId,
                ctx = ctx,
            )
        }
        if (found != null && found.uri.scheme != ExtensionAudio.SCHEME) {
            withContext(Dispatchers.Main) { LocalPlayer.play(listOf(found), 0, context = track.name) }
            return true
        }
    }
    if (track.spotifyTrackId.isNotBlank()) {
        val song = SongsModel(
            id = track.key.hashCode(),
            title = track.name,
            album = "",
            singer = track.subtitle,
            coverUri = track.coverUri,
            url = "spotify:track:${track.spotifyTrackId}",
            spotifyTrackId = track.spotifyTrackId,
        )
        return if (!isGuest) {
            withContext(Dispatchers.Main) { SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true) }
            true
        } else {
            ExtensionAudio.playList(listOf(song), song, track.name, false)
        }
    }
    return false
}

private suspend fun saveWrappedAsLocalPlaylist(
    context: android.content.Context,
    title: String,
    tracks: List<WrappedRankItem>,
    isGuest: Boolean = GuestSession.active,
): String? {
    val locals = withContext(Dispatchers.IO) {
        val hasPerm = LocalMusic.hasPermission(context)
        LocalPlaylists.init(context)
        val localTracks = buildList {
            if (hasPerm) {
                runCatching { addAll(LocalMusic.tracks(context)) }
            }
            if (isGuest) addAll(GuestListening.recent.value)
            runCatching { addAll(OfflineStore.list().map(OfflineStore::toLocalTrack)) }
        }
        val ctx = com.music.spotui.data.local.TrackIdentity.ResolutionContext(
            localTracks = localTracks,
            playlistItems = LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest),
            hasAudioPermission = hasPerm,
        )
        tracks.mapNotNull { t ->
            val fromLocal = com.music.spotui.data.local.TrackIdentity.resolveLocalTrack(
                key = t.key,
                mediaUri = t.mediaUri,
                mediaStoreId = t.mediaStoreId,
                spotifyTrackId = t.spotifyTrackId,
                ctx = ctx,
            )
            fromLocal ?: t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { id ->
                ExtensionAudio.localTrack(
                    SongsModel(0, t.name, "", t.subtitle, t.coverUri, "spotify:track:$id", id),
                )
            }
        }
    }
    if (locals.isEmpty()) return null
    return withContext(Dispatchers.Main) {
        val created = LocalPlaylists.create(title)
        locals.forEach { LocalPlaylists.add(created.id, it) }
        created.id
    }
}
