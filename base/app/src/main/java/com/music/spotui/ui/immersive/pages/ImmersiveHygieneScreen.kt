package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.local.HygieneReport
import com.music.spotui.data.local.LibraryHygieneEngine
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.expressivePress
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ImmersiveHygieneScreen(
    navController: NavController,
    isGuest: Boolean = false,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<HygieneReport?>(null) }
    var scanning by remember { mutableStateOf(true) }

    fun triggerScan() {
        scope.launch {
            scanning = true
            report = LibraryHygieneEngine.scan(ctx, isGuest = isGuest)
            scanning = false
        }
    }

    LaunchedEffect(isGuest) {
        triggerScan()
    }

    ImmersiveHygieneContent(
        report = report,
        scanning = scanning,
        isGuest = isGuest,
        onBack = { navController.popBackStack() },
        onRescan = { triggerScan() },
        onCleanDuplicates = {
            val current = report ?: return@ImmersiveHygieneContent
            val removed = LibraryHygieneEngine.cleanDuplicatePlaylistEntries(current.duplicatePlaylistTracks)
            Toast.makeText(ctx, ctx.getString(R.string.hygiene_cleaned_toast, removed), Toast.LENGTH_SHORT).show()
            triggerScan()
        },
        onPruneMissing = {
            val current = report ?: return@ImmersiveHygieneContent
            val removed = LibraryHygieneEngine.cleanMissingPlaylistEntries(current.missingPlaylistEntries)
            Toast.makeText(ctx, ctx.getString(R.string.hygiene_cleaned_toast, removed), Toast.LENGTH_SHORT).show()
            triggerScan()
        },
        onCleanStaleDownloads = {
            val current = report ?: return@ImmersiveHygieneContent
            val removed = LibraryHygieneEngine.cleanStaleDownloads(current.staleDownloads)
            Toast.makeText(ctx, ctx.getString(R.string.hygiene_cleaned_toast, removed), Toast.LENGTH_SHORT).show()
            triggerScan()
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveHygieneContent(
    report: HygieneReport?,
    scanning: Boolean,
    isGuest: Boolean,
    onBack: () -> Unit,
    onRescan: () -> Unit,
    onCleanDuplicates: () -> Unit,
    onPruneMissing: () -> Unit,
    onCleanStaleDownloads: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isClean = report != null && report.totalIssues == 0
    val heroShape = if (isClean) MaterialShapes.Sunny.toShape() else MaterialShapes.Cookie9Sided.toShape()
    val rescanInteraction = remember { MutableInteractionSource() }

    ImmersivePage(
        title = stringResource(R.string.hygiene_title),
        onBack = onBack,
    ) {
        item(key = "hygiene:hero") {
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = if (isClean) scheme.primaryContainer else scheme.tertiaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val contentColor = if (isClean) scheme.onPrimaryContainer else scheme.onTertiaryContainer
                        Surface(
                            shape = heroShape,
                            color = contentColor.copy(alpha = 0.14f),
                            modifier = Modifier.size(56.dp),
                        ) {
                            Icon(
                                imageVector = if (isClean) Icons.Rounded.CheckCircle else Icons.Rounded.CleaningServices,
                                contentDescription = null,
                                tint = contentColor,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.hygiene_eyebrow),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = contentColor.copy(alpha = 0.78f),
                            )
                            Text(
                                text = when {
                                    scanning || report == null -> stringResource(R.string.hygiene_scanning)
                                    isClean -> stringResource(R.string.hygiene_hero_clean)
                                    else -> stringResource(R.string.hygiene_hero_issues, report.totalIssues)
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = contentColor,
                            )
                            if (report != null) {
                                Text(
                                    text = stringResource(
                                        R.string.hygiene_hero_summary,
                                        report.healthScore,
                                        formatMegabytes(report.reclaimableBytes),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = contentColor.copy(alpha = 0.84f),
                                )
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = onRescan,
                        enabled = !scanning,
                        shape = CircleShape,
                        interactionSource = rescanInteraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .expressivePress(rescanInteraction),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.hygiene_rescan_button),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        if (report != null) {
            item(key = "hygiene:duplicates") {
                HygieneCategoryCard(
                    icon = Icons.Rounded.LibraryMusic,
                    title = stringResource(R.string.hygiene_cat_duplicates),
                    subtitle = if (report.duplicatePlaylistTracks.isEmpty()) {
                        stringResource(R.string.hygiene_cat_clean)
                    } else {
                        stringResource(R.string.hygiene_cat_duplicates_count, report.duplicatePlaylistTracks.size)
                    },
                    previewLines = report.duplicatePlaylistTracks.take(4).map { "${it.title} · ${it.playlistName}" },
                    actionLabel = if (report.duplicatePlaylistTracks.isNotEmpty()) {
                        stringResource(R.string.hygiene_action_remove_duplicates)
                    } else null,
                    onAction = onCleanDuplicates,
                )
            }

            item(key = "hygiene:missing") {
                HygieneCategoryCard(
                    icon = Icons.Rounded.BrokenImage,
                    title = stringResource(R.string.hygiene_cat_missing),
                    subtitle = if (report.missingPlaylistEntries.isEmpty()) {
                        stringResource(R.string.hygiene_cat_clean)
                    } else {
                        stringResource(R.string.hygiene_cat_missing_count, report.missingPlaylistEntries.size)
                    },
                    previewLines = report.missingPlaylistEntries.take(4).map { "${it.title} · ${it.playlistName}" },
                    actionLabel = if (report.missingPlaylistEntries.isNotEmpty()) {
                        stringResource(R.string.hygiene_action_prune_missing)
                    } else null,
                    onAction = onPruneMissing,
                )
            }

            if (!isGuest) {
                item(key = "hygiene:stale") {
                    HygieneCategoryCard(
                        icon = Icons.Rounded.DeleteSweep,
                        title = stringResource(R.string.hygiene_cat_stale),
                        subtitle = if (report.staleDownloads.isEmpty()) {
                            stringResource(R.string.hygiene_cat_clean)
                        } else {
                            stringResource(
                                R.string.hygiene_cat_stale_count,
                                report.staleDownloads.size,
                                formatMegabytes(report.reclaimableBytes),
                            )
                        },
                        previewLines = report.staleDownloads.take(4).map {
                            "${it.title} · ${formatMegabytes(it.bytes)} (${it.ageDays}d)"
                        },
                        actionLabel = if (report.staleDownloads.isNotEmpty()) {
                            stringResource(R.string.hygiene_action_free_storage, formatMegabytes(report.reclaimableBytes))
                        } else null,
                        onAction = onCleanStaleDownloads,
                    )
                }
            }

            item(key = "hygiene:local-dupes") {
                HygieneCategoryCard(
                    icon = Icons.Rounded.FolderCopy,
                    title = stringResource(R.string.hygiene_cat_local_dupes),
                    subtitle = if (report.duplicateLocalFiles.isEmpty()) {
                        stringResource(R.string.hygiene_cat_clean)
                    } else {
                        stringResource(R.string.hygiene_cat_local_dupes_count, report.duplicateLocalFiles.size)
                    },
                    previewLines = report.duplicateLocalFiles.take(4).map {
                        "${it.title} — ${it.artist.ifBlank { "?" }} (${it.paths.size}x)"
                    },
                    actionLabel = null,
                    footerNote = if (report.duplicateLocalFiles.isNotEmpty()) {
                        stringResource(R.string.hygiene_local_readonly_note)
                    } else null,
                    onAction = {},
                )
            }

            item(key = "hygiene:privacy-note") {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = scheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(R.string.hygiene_on_device_footer),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HygieneCategoryCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    previewLines: List<String>,
    actionLabel: String?,
    footerNote: String? = null,
    onAction: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val badgeShape = MaterialShapes.Pill.toShape()

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = scheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = badgeShape,
                    color = scheme.secondaryContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = scheme.onSecondaryContainer,
                        modifier = Modifier.padding(9.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            if (previewLines.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    previewLines.forEach { line ->
                        Text(
                            text = "• $line",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurface.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (footerNote != null) {
                Text(
                    text = footerNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }

            if (actionLabel != null) {
                Button(
                    onClick = onAction,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                    interactionSource = interaction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .expressivePress(interaction),
                ) {
                    Text(actionLabel, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun formatMegabytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
