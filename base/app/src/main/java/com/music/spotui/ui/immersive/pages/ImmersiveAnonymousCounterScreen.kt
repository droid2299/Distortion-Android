package com.music.spotui.ui.immersive.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.AnonymousActiveCounter
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.look.rememberReduceMotion

@Composable
internal fun ImmersiveAnonymousCounterScreen(
    navController: NavController,
) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val enabled = AnonymousActiveCounter.enabled
    val status = remember(enabled, tick) { AnonymousActiveCounter.status(context) }

    LaunchedEffect(Unit) {
        AnonymousActiveCounter.init(context)
        tick++
    }

    ImmersiveAnonymousCounterContent(
        status = status,
        onToggle = { next ->
            AnonymousActiveCounter.setEnabled(context, next)
            tick++
        },
        onBack = { navController.popBackStack() },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveAnonymousCounterContent(
    status: AnonymousActiveCounter.LocalStatus,
    onToggle: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduce = rememberReduceMotion()
    val heroInteraction = remember { MutableInteractionSource() }

    val heroCorner by animateDpAsState(
        targetValue = if (status.enabled) 28.dp else 20.dp,
        animationSpec = if (reduce) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "anon-hero-corner",
    )
    val heroBg by animateColorAsState(
        targetValue = if (status.enabled) scheme.primaryContainer else scheme.surfaceContainerHigh,
        label = "anon-hero-bg",
    )
    val heroFg by animateColorAsState(
        targetValue = if (status.enabled) scheme.onPrimaryContainer else scheme.onSurface,
        label = "anon-hero-fg",
    )

    ImmersivePage(
        title = stringResource(R.string.anon_counter_title),
        onBack = onBack,
    ) {
        item(key = "anon:hero") {
            Surface(
                onClick = { onToggle(!status.enabled) },
                shape = RoundedCornerShape(heroCorner),
                color = heroBg,
                interactionSource = heroInteraction,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 10.dp)
                    .expressivePress(heroInteraction),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = heroFg.copy(alpha = 0.14f),
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                if (status.enabled) Icons.Rounded.Insights else Icons.Rounded.Block,
                                contentDescription = null,
                                tint = heroFg,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.anon_counter_eyebrow),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = heroFg.copy(alpha = 0.78f),
                            )
                            Text(
                                text = stringResource(
                                    if (status.enabled) R.string.anon_counter_state_on else R.string.anon_counter_state_off,
                                ),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 22.sp,
                                ),
                                color = heroFg,
                            )
                        }
                        Switch(
                            checked = status.enabled,
                            onCheckedChange = onToggle,
                        )
                    }
                    Text(
                        text = stringResource(R.string.anon_counter_hero_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = heroFg.copy(alpha = 0.88f),
                    )
                }
            }
        }

        item(key = "anon:payload-header") {
            SectionHeader(stringResource(R.string.anon_counter_payload_header))
        }

        item(key = "anon:payload-card") {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = scheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Code,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(R.string.anon_counter_payload_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = scheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = status.samplePayload,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.primary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.anon_counter_payload_legend),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "anon:never-header") {
            SectionHeader(stringResource(R.string.anon_counter_never_header))
        }

        item(key = "anon:never-card") {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = scheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val guarantees = listOf(
                        R.string.anon_counter_never_ids,
                        R.string.anon_counter_never_ip,
                        R.string.anon_counter_never_music,
                        R.string.anon_counter_never_sdks,
                    )
                    guarantees.forEach { res ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = scheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(res),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = scheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }
        }

        item(key = "anon:status-header") {
            SectionHeader(stringResource(R.string.anon_counter_status_header))
        }

        item(key = "anon:status-tiles") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CounterStatusTile(
                    label = stringResource(R.string.anon_counter_last_daily),
                    value = status.lastDay.ifBlank { stringResource(R.string.anon_counter_not_yet) },
                    modifier = Modifier.weight(1f),
                )
                CounterStatusTile(
                    label = stringResource(R.string.anon_counter_last_monthly),
                    value = status.lastMonth.ifBlank { stringResource(R.string.anon_counter_not_yet) },
                    modifier = Modifier.weight(1f),
                )
            }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = scheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(
                            if (status.configured) R.string.anon_counter_endpoint_active
                            else R.string.anon_counter_endpoint_unconfigured,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun CounterStatusTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainer,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
            )
        }
    }
}

/**
 * Calm, one-time Material 3 Expressive transparency notice shown before the very first anonymous
 * count ping fires (only in builds with an endpoint configured). Users can keep it on or opt out
 * immediately before any network call happens.
 */
@Composable
internal fun AnonymousCounterHost(
    showingLogin: Boolean = false,
    inPip: Boolean = false,
) {
    val context = LocalContext.current
    val configured = remember { AnonymousActiveCounter.isConfigured() }
    val enabled = AnonymousActiveCounter.enabled
    val dismissed = AnonymousActiveCounter.noticeDismissed

    // Once the user has seen the one-time notice (and kept it on), check for a new UTC period while visible.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, configured, enabled, dismissed) {
        if (!configured || !enabled || !dismissed) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(4_000L)
            while (isActive) {
                AnonymousActiveCounter.pingIfNeeded(context)
                delay(AnonymousActiveCounter.nextCheckDelayMs())
            }
        }
    }

    if (!configured || dismissed || showingLogin || inPip) return

    AnonymousCounterNoticeDialog(
        samplePayload = remember { AnonymousActiveCounter.status(context).samplePayload },
        onKeepOn = { AnonymousActiveCounter.setEnabled(context, true) },
        onTurnOff = { AnonymousActiveCounter.setEnabled(context, false) },
    )
}

@Composable
internal fun AnonymousCounterNoticeDialog(
    samplePayload: String,
    onKeepOn: () -> Unit,
    onTurnOff: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onKeepOn,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Insights, contentDescription = null, tint = scheme.primary) },
        title = {
            Text(
                text = stringResource(R.string.anon_counter_notice_title),
                fontWeight = FontWeight.ExtraBold,
                color = scheme.onSurface,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.anon_counter_notice_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = scheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = samplePayload,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onKeepOn, shape = CircleShape) {
                Text(stringResource(R.string.anon_counter_notice_keep), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onTurnOff) {
                Text(stringResource(R.string.anon_counter_notice_turn_off))
            }
        },
    )
}
