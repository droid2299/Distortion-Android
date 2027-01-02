package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.preferences.AudioOutputKind
import com.music.spotui.data.preferences.ConnectedAudioOutput
import com.music.spotui.data.preferences.DeviceAudioProfiles
import com.music.spotui.data.preferences.DeviceEqProfile
import com.music.spotui.data.preferences.EqPreset
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.di.EqBands
import com.music.spotui.di.Spatial
import com.music.spotui.di.VocalBalance
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.look.ThinSlider
import com.music.spotui.ui.screens.dbText
import com.music.spotui.ui.screens.eqBandLabel
import com.music.spotui.ui.screens.eqPresetLabel
import com.music.spotui.ui.screens.speedText
import com.music.spotui.ui.screens.widthStep
import com.music.spotui.ui.screens.widthText

/**
 * Settings > Playback > Equalizer (Immersive): includes Material 3 Expressive Per-Headphone
 * Auto-EQ profiles, Adaptive Acoustic EQ, 10-band curve preview, spatial width, speed, and
 * silence skipping — identical in Signed-In and Guest modes.
 */
@Composable
fun ImmersiveEqualizerScreen(navController: NavController) {
    val ctx = LocalContext.current
    val pref = EqualizerPref
    var presets by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        DeviceAudioProfiles.refreshActiveOutput(ctx, applyIfAuto = false)
    }

    if (presets) {
        BackHandler { presets = false }
        ImmersivePage(title = stringResource(R.string.equalizer_preset), onBack = { presets = false }) {
            immersiveGroup("presets") {
                for (p in EqPreset.entries.filter { it != EqPreset.CUSTOM || pref.preset == EqPreset.CUSTOM }) row {
                    ImmersiveChoiceRow(stringResource(eqPresetLabel(p)), selected = pref.preset == p,
                        onClick = { pref.setPreset(ctx, p); presets = false })
                }
            }
        }
        return
    }

    val activeOutput = DeviceAudioProfiles.activeOutput
    val savedProfiles = DeviceAudioProfiles.profiles.values.toList()
    val hasProfileForActive = DeviceAudioProfiles.profiles.containsKey(activeOutput.key)

    ImmersivePage(title = stringResource(R.string.equalizer_title), onBack = { navController.popBackStack() }) {
        item(key = "autoeq:hero") {
            DeviceAutoEqHeroCard(
                output = activeOutput,
                gains = pref.gains,
                enabled = pref.enabled,
                hasSavedProfile = hasProfileForActive,
                savedProfiles = savedProfiles,
                onSaveCurrent = {
                    val saved = DeviceAudioProfiles.saveCurrentForActiveDevice(ctx)
                    Toast.makeText(
                        ctx,
                        ctx.getString(R.string.autoeq_saved_toast, saved.displayName),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                onApplyProfile = { profile ->
                    EqualizerPref.applyDeviceProfile(ctx, profile)
                },
                onDeleteProfile = { key ->
                    DeviceAudioProfiles.deleteProfile(key)
                },
            )
        }
        immersiveGroup("autoeq-settings", headerRes = R.string.autoeq_section_header) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.autoeq_auto_switch_title),
                    checked = DeviceAudioProfiles.autoSwitch,
                    onChecked = { DeviceAudioProfiles.setAutoSwitch(ctx, it) },
                    detail = stringResource(R.string.autoeq_auto_switch_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.autoeq_adaptive_title),
                    checked = DeviceAudioProfiles.adaptiveEq,
                    onChecked = { DeviceAudioProfiles.setAdaptiveEq(ctx, it) },
                    detail = stringResource(R.string.autoeq_adaptive_detail),
                )
            }
        }
        immersiveBlock("scope") {
            Text(stringResource(R.string.equalizer_scope), style = Immersive.Caption, textAlign = TextAlign.Start)
        }
        immersiveGroup("eq", footerRes = R.string.equalizer_enable_detail) {
            row { ImmersiveSwitchRow(stringResource(R.string.equalizer_enable), checked = pref.enabled, onChecked = { pref.setEnabled(ctx, it) }) }
            row {
                ImmersiveGroupRow(stringResource(R.string.equalizer_preset), value = stringResource(eqPresetLabel(pref.preset)),
                    chevron = true, enabled = pref.enabled, onClick = { presets = true })
            }
        }
        immersiveGroup("bands", headerRes = R.string.equalizer_bands, footerRes = R.string.equalizer_preamp_detail) {
            val gains = pref.gains
            for (band in 0 until EqBands.COUNT) row {
                DbRow(eqBandLabel(band), gains[band], EqBands.MIN_DB, EqBands.MAX_DB, pref.enabled,
                    onChange = { pref.setGain(ctx, band, it, save = false) }, onDone = { pref.save(ctx) })
            }
            row {
                DbRow(stringResource(R.string.equalizer_preamp), pref.preamp, EqBands.PREAMP_MIN_DB, EqBands.PREAMP_MAX_DB, pref.enabled,
                    onChange = { pref.setPreamp(ctx, it, save = false) }, onDone = { pref.save(ctx) })
            }
            row {
                ImmersiveGroupRow(stringResource(R.string.equalizer_reset), enabled = pref.enabled,
                    onClick = { pref.setPreset(ctx, EqPreset.FLAT) })
            }
        }
        immersiveGroup("spatial", headerRes = R.string.spatial_title, footerRes = R.string.spatial_detail) {
            row { ImmersiveSwitchRow(stringResource(R.string.spatial_enable), checked = pref.spatial, onChecked = { pref.setSpatial(ctx, it) }) }
            row {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp)) {
                    Text(stringResource(R.string.spatial_width), style = Immersive.Body.copy(color = if (pref.spatial) Immersive.Text else Immersive.TextTertiary),
                        modifier = Modifier.width(64.dp))
                    val min = Spatial.MIN_WIDTH
                    val max = Spatial.MAX_WIDTH
                    ThinSlider(
                        value = (pref.spatialWidth - min) / (max - min),
                        onValueChange = { if (pref.spatial) pref.setSpatialWidth(ctx, widthStep(min + it * (max - min)), save = false) },
                        onValueChangeFinished = { pref.setSpatialWidth(ctx, pref.spatialWidth) },
                        modifier = Modifier.weight(1f),
                        activeColor = if (pref.spatial) Immersive.Accent else Immersive.TextTertiary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(widthText(pref.spatialWidth), style = Immersive.Caption, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
                }
            }
        }
        item(key = "vocal-balance:card") {
            VocalBalanceExpressiveCard(
                balance = pref.vocalBalance,
                onBalanceChange = { pref.setVocalBalance(ctx, it, save = false) },
                onBalanceCommit = { pref.setVocalBalance(ctx, pref.vocalBalance, save = true) },
                onPresetClick = { presetVal -> pref.setVocalBalance(ctx, presetVal, save = true) },
            )
        }
        immersiveGroup("speed", headerRes = R.string.equalizer_speed, footerRes = R.string.equalizer_speed_detail) {
            row {
                ImmersiveSegmentedControl(
                    options = EqualizerPref.SPEEDS.map(::speedText),
                    selectedIndex = EqualizerPref.SPEEDS.indexOf(pref.speed).coerceAtLeast(0),
                    onSelect = { pref.setSpeed(ctx, EqualizerPref.SPEEDS[it]) },
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        immersiveGroup("silences") {
            row {
                ImmersiveSwitchRow(stringResource(R.string.equalizer_skip_silence), checked = pref.skipSilence,
                    onChecked = { pref.setSkipSilence(ctx, it) }, detail = stringResource(R.string.equalizer_skip_silence_detail))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun DeviceAutoEqHeroCard(
    output: ConnectedAudioOutput,
    gains: FloatArray,
    enabled: Boolean,
    hasSavedProfile: Boolean,
    savedProfiles: List<DeviceEqProfile>,
    onSaveCurrent: () -> Unit,
    onApplyProfile: (DeviceEqProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val saveInteraction = remember { MutableInteractionSource() }
    val icon = when (output.kind) {
        AudioOutputKind.BLUETOOTH -> Icons.Rounded.BluetoothAudio
        AudioOutputKind.USB -> Icons.Rounded.Usb
        AudioOutputKind.WIRED -> Icons.Rounded.Headphones
        AudioOutputKind.SPEAKER -> Icons.Rounded.Speaker
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = scheme.primaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = scheme.onPrimaryContainer.copy(alpha = 0.14f),
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = scheme.onPrimaryContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.autoeq_connected_eyebrow),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onPrimaryContainer.copy(alpha = 0.78f),
                    )
                    Text(
                        text = output.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = scheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hasSavedProfile) {
                    Surface(
                        shape = CircleShape,
                        color = scheme.onPrimaryContainer.copy(alpha = 0.16f),
                    ) {
                        Text(
                            text = stringResource(R.string.autoeq_pinned_badge),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            EqCurveCanvas(
                gains = gains,
                active = enabled,
                lineColor = scheme.onPrimaryContainer,
                fillColor = scheme.onPrimaryContainer.copy(alpha = 0.18f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
            )

            Button(
                onClick = onSaveCurrent,
                shape = CircleShape,
                interactionSource = saveInteraction,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .expressivePress(saveInteraction),
            ) {
                Icon(Icons.Rounded.BookmarkAdded, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (hasSavedProfile) R.string.autoeq_update_button else R.string.autoeq_save_button,
                    ),
                    fontWeight = FontWeight.Bold,
                )
            }

            if (savedProfiles.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    savedProfiles.forEach { profile ->
                        Surface(
                            onClick = { onApplyProfile(profile) },
                            shape = CircleShape,
                            color = scheme.surfaceContainerLowest.copy(alpha = 0.85f),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = profile.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(
                                    onClick = { onDeleteProfile(profile.deviceKey) },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.autoeq_delete_profile_cd),
                                        modifier = Modifier.size(14.dp),
                                        tint = scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EqCurveCanvas(
    gains: FloatArray,
    active: Boolean,
    lineColor: androidx.compose.ui.graphics.Color,
    fillColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val count = gains.size
        if (count < 2) return@Canvas
        val w = size.width
        val h = size.height
        val midY = h / 2f
        val range = (EqBands.MAX_DB - EqBands.MIN_DB).coerceAtLeast(1f)

        // Subtle 0 dB reference line.
        drawLine(
            color = lineColor.copy(alpha = 0.22f),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.5f,
        )

        val points = List(count) { i ->
            val x = w * (i.toFloat() / (count - 1))
            val norm = ((gains[i] - EqBands.MIN_DB) / range).coerceIn(0f, 1f)
            val y = h - norm * h
            Offset(x, y)
        }
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 0 until points.lastIndex) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val cx = (p0.x + p1.x) / 2f
                cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
            }
        }
        val fill = Path().apply {
            addPath(path)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                listOf(fillColor.copy(alpha = if (active) 0.30f else 0.10f), fillColor.copy(alpha = 0f)),
            ),
        )
        drawPath(
            path = path,
            color = lineColor.copy(alpha = if (active) 1f else 0.4f),
            style = Stroke(width = 4.5f, cap = StrokeCap.Round),
        )
    }
}

/** One band (or the preamp): its name, the look's thin slider in 0.5 dB steps, its gain. */
@Composable
private fun DbRow(label: String, value: Float, min: Float, max: Float, enabled: Boolean, onChange: (Float) -> Unit, onDone: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp)) {
        Text(label, style = Immersive.Body.copy(color = if (enabled) Immersive.Text else Immersive.TextTertiary), modifier = Modifier.width(64.dp))
        ThinSlider(
            value = (value - min) / (max - min),
            onValueChange = { if (enabled) onChange(Math.round((min + it * (max - min)) * 2) / 2f) },
            onValueChangeFinished = onDone,
            modifier = Modifier.weight(1f),
            activeColor = if (enabled) Immersive.Accent else Immersive.TextTertiary,
        )
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.equalizer_db, dbText(value)), style = Immersive.Caption, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun VocalBalanceExpressiveCard(
    balance: Float,
    onBalanceChange: (Float) -> Unit,
    onBalanceCommit: () -> Unit,
    onPresetClick: (Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val normalizedStep = VocalBalance.normalizeStep(balance)
    val normalizedBalance = VocalBalance.stepToFloat(normalizedStep)
    val pct = normalizedStep * VocalBalance.STEP_PERCENT
    val statusText = when {
        normalizedStep < 0 -> stringResource(R.string.vocal_balance_state_karaoke, pct)
        normalizedStep > 0 -> stringResource(R.string.vocal_balance_state_boost, pct)
        else -> stringResource(R.string.vocal_balance_state_balanced)
    }
    val badgeShape = MaterialShapes.Cookie7Sided.toShape()

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = scheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = badgeShape,
                    color = scheme.onSecondaryContainer.copy(alpha = 0.14f),
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.Rounded.RecordVoiceOver,
                        contentDescription = null,
                        tint = scheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vocal_balance_eyebrow),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSecondaryContainer.copy(alpha = 0.78f),
                    )
                    Text(
                        text = stringResource(R.string.vocal_balance_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = scheme.onSecondaryContainer,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = scheme.onSecondaryContainer.copy(alpha = 0.14f),
                    modifier = Modifier.testTag("vocal_balance_status"),
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val presets = listOf(
                    Triple(R.string.vocal_balance_preset_karaoke, VocalBalance.KARAOKE_PRESET, "vocal_balance_preset_karaoke"),
                    Triple(R.string.vocal_balance_preset_balanced, VocalBalance.NEUTRAL, "vocal_balance_preset_balanced"),
                    Triple(R.string.vocal_balance_preset_podcast, VocalBalance.PODCAST_BOOST_PRESET, "vocal_balance_preset_podcast"),
                )
                presets.forEach { (labelRes, presetValue, tag) ->
                    val isSelected = VocalBalance.isPresetSelected(normalizedBalance, presetValue)
                    val interaction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = { onPresetClick(VocalBalance.normalize(presetValue)) },
                        shape = RoundedCornerShape(if (isSelected) 16.dp else 999.dp),
                        color = if (isSelected) scheme.primary else scheme.surfaceContainerLowest.copy(alpha = 0.75f),
                        interactionSource = interaction,
                        modifier = Modifier
                            .weight(1f)
                            .testTag(tag)
                            .semantics { selected = isSelected }
                            .expressivePress(interaction),
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (isSelected) scheme.onPrimary else scheme.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ThinSlider(
                    value = ((normalizedBalance - VocalBalance.MIN) / (VocalBalance.MAX - VocalBalance.MIN)).coerceIn(0f, 1f),
                    onValueChange = { frac ->
                        val raw = VocalBalance.MIN + frac * (VocalBalance.MAX - VocalBalance.MIN)
                        onBalanceChange(VocalBalance.normalize(raw))
                    },
                    onValueChangeFinished = onBalanceCommit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vocal_balance_slider"),
                    activeColor = scheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.vocal_balance_scale_reduce),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSecondaryContainer.copy(alpha = 0.72f),
                    )
                    Text(
                        text = stringResource(R.string.vocal_balance_scale_neutral),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSecondaryContainer.copy(alpha = 0.72f),
                    )
                    Text(
                        text = stringResource(R.string.vocal_balance_scale_boost),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSecondaryContainer.copy(alpha = 0.72f),
                    )
                }
            }

            Text(
                text = stringResource(R.string.vocal_balance_detail),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSecondaryContainer.copy(alpha = 0.80f),
            )
        }
    }
}
