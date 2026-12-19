package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.local.CleanupOutcome
import com.music.spotui.data.local.DuplicateMatchKind
import com.music.spotui.data.local.DuplicatePlaylistEntry
import com.music.spotui.data.local.HygieneReport
import com.music.spotui.data.local.HygieneSourceHealth
import com.music.spotui.data.local.LibraryHygieneEngine
import com.music.spotui.data.local.MissingPlaylistEntry
import com.music.spotui.data.local.StaleDownloadEntry
import com.music.spotui.data.local.UriPresence
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.expressivePress
import kotlinx.coroutines.launch
import java.util.Locale

private data class SelectableHygieneRow(
    val id: String,
    val label: String,
    val detail: String? = null,
    val sectionHeader: String? = null,
)

private sealed interface PendingHygieneCleanup {
    val scanGeneration: Long
    data class Duplicates(val entries: List<DuplicatePlaylistEntry>, override val scanGeneration: Long) : PendingHygieneCleanup
    data class Missing(val entries: List<MissingPlaylistEntry>, override val scanGeneration: Long) : PendingHygieneCleanup
    data class StaleDownloads(val entries: List<StaleDownloadEntry>, override val scanGeneration: Long) : PendingHygieneCleanup
}

/**
 * Coordinates Library Hygiene scans so explicit scans always refresh MediaStore, superseded scans
 * are cancelled, `scanning` is always cleared in `finally` for the latest token, and only results
 * matching the latest `(isGuest, permissionGeneration)` are published.
 */
internal class HygieneScanCoordinator(
    private val scope: CoroutineScope,
    private val currentIsGuest: () -> Boolean,
    private val checkMediaPermission: () -> Boolean,
    private val runScan: suspend (isGuest: Boolean, refresh: Boolean) -> HygieneReport,
    private val onScanningChanged: (Boolean) -> Unit,
    private val onReportPublished: (HygieneReport) -> Unit,
) {
    private val tokenCounter = AtomicLong(0L)
    private var activeJob: Job? = null

    fun trigger(refresh: Boolean = true): Job {
        activeJob?.cancel()
        val token = tokenCounter.incrementAndGet()
        val modeAtStart = currentIsGuest()
        val permAtStart = checkMediaPermission()
        onScanningChanged(true)
        val job = scope.launch {
            try {
                val result = runScan(modeAtStart, refresh)
                if (token == tokenCounter.get() && modeAtStart == currentIsGuest()) {
                    val permNow = checkMediaPermission()
                    if (permNow != permAtStart) {
                        if (!permNow) {
                            onReportPublished(
                                result.copy(
                                    staleDownloads = emptyList(),
                                    duplicateLocalFiles = emptyList(),
                                    scannedLocalFiles = 0,
                                    scanHealth = result.scanHealth.copy(
                                        localMedia = HygieneSourceHealth.PERMISSION_DENIED,
                                    ),
                                ),
                            )
                        } else {
                            // Permission was granted mid-scan: start a fresh scan with current permission.
                            trigger(refresh = true)
                        }
                    } else {
                        onReportPublished(result)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (token == tokenCounter.get()) {
                    onScanningChanged(false)
                }
            }
        }
        activeJob = job
        return job
    }

    fun cancel() {
        tokenCounter.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        onScanningChanged(false)
    }
}

@Composable
fun ImmersiveHygieneScreen(
    navController: NavController,
    isGuest: Boolean = false,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<HygieneReport?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var cleaning by remember { mutableStateOf(false) }
    var cleanupProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var latestIsGuest by remember { mutableStateOf(isGuest) }
    latestIsGuest = isGuest

    val coordinator = remember(ctx, scope) {
        HygieneScanCoordinator(
            scope = scope,
            currentIsGuest = { latestIsGuest },
            checkMediaPermission = { LibraryHygieneEngine.checkMediaPermission(ctx) },
            runScan = { guestMode, refresh ->
                LibraryHygieneEngine.scan(ctx, isGuest = guestMode, refresh = refresh)
            },
            onScanningChanged = { scanning = it },
            onReportPublished = { report = it },
        )
    }

    fun triggerScan(refresh: Boolean = true) {
        coordinator.trigger(refresh = refresh)
    }

    DisposableEffect(coordinator) {
        onDispose { coordinator.cancel() }
    }

    fun showOutcomeToast(outcome: CleanupOutcome) {
        val message = if (outcome.skipped == 0 && outcome.failed == 0) {
            ctx.getString(R.string.hygiene_cleaned_toast, outcome.committed)
        } else {
            ctx.getString(
                R.string.hygiene_cleaned_summary_toast,
                outcome.committed,
                outcome.skipped,
                outcome.failed,
            )
        }
        Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
    }

    fun runCleanup(total: Int, block: suspend ((Int, Int) -> Unit) -> CleanupOutcome) {
        if (cleaning) return
        cleaning = true
        cleanupProgress = 0 to total
        scope.launch {
            try {
                val outcome = block { done, count ->
                    cleanupProgress = done to count
                }
                showOutcomeToast(outcome)
            } finally {
                cleaning = false
                cleanupProgress = null
            }
            triggerScan()
        }
    }

    LaunchedEffect(isGuest) {
        triggerScan(refresh = true)
    }

    ImmersiveHygieneContent(
        report = report,
        scanning = scanning,
        cleaning = cleaning,
        cleanupProgress = cleanupProgress,
        isGuest = isGuest,
        onBack = { navController.popBackStack() },
        onRescan = { if (!cleaning) triggerScan(refresh = true) },
        onCleanDuplicates = { selected ->
            runCleanup(selected.size) { onProgress ->
                LibraryHygieneEngine.cleanDuplicatePlaylistEntries(selected, onProgress = onProgress)
            }
        },
        onPruneMissing = { selected ->
            runCleanup(selected.size) { onProgress ->
                LibraryHygieneEngine.cleanMissingPlaylistEntries(ctx, selected, onProgress = onProgress)
            }
        },
        onCleanStaleDownloads = { selected ->
            runCleanup(selected.size) { onProgress ->
                LibraryHygieneEngine.cleanStaleDownloads(ctx, selected, onProgress = onProgress)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveHygieneContent(
    report: HygieneReport?,
    scanning: Boolean,
    cleaning: Boolean = false,
    cleanupProgress: Pair<Int, Int>? = null,
    isGuest: Boolean,
    onBack: () -> Unit,
    onRescan: () -> Unit,
    onCleanDuplicates: (List<DuplicatePlaylistEntry>) -> Unit,
    onPruneMissing: (List<MissingPlaylistEntry>) -> Unit,
    onCleanStaleDownloads: (List<StaleDownloadEntry>) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isIncomplete = report?.isIncomplete == true
    val isClean = report != null && report.isSpotless
    val heroShape = when {
        isIncomplete -> MaterialShapes.Pill.toShape()
        isClean -> MaterialShapes.Sunny.toShape()
        else -> MaterialShapes.Cookie9Sided.toShape()
    }
    val rescanInteraction = remember { MutableInteractionSource() }

    // Default both ambiguous metadata suggestions, intentional repeated URIs, and verified missing
    // links unchecked so users explicitly select and confirm every removal.
    var selectedDupIds by remember(report) { mutableStateOf(emptySet<String>()) }
    var selectedMissingIds by remember(report) { mutableStateOf(emptySet<String>()) }
    var selectedStaleIds by remember(report) {
        mutableStateOf(
            if (report == null || report.isIncomplete || !report.scanHealth.staleEvidenceTrusted) {
                emptySet()
            } else {
                report.staleDownloads.map { it.trackId }.toSet()
            },
        )
    }
    var pendingCleanup by remember(report) { mutableStateOf<PendingHygieneCleanup?>(null) }
    var submittedForReport by remember(report) { mutableStateOf(false) }

    val unknownDurationLabel = stringResource(R.string.hygiene_dup_duration_unknown)
    val exactBadge = stringResource(R.string.hygiene_dup_badge_exact)
    val possibleBadge = stringResource(R.string.hygiene_dup_badge_possible)
    val exactHeader = stringResource(R.string.hygiene_dup_section_exact)
    val possibleHeader = stringResource(R.string.hygiene_dup_section_possible)
    val dupTitle = stringResource(R.string.hygiene_cat_duplicates)
    val missingTitle = stringResource(R.string.hygiene_cat_missing)
    val staleTitle = stringResource(R.string.hygiene_cat_stale)
    val cleanLabel = stringResource(R.string.hygiene_cat_clean)
    val sourceUnavailableLabel = stringResource(R.string.hygiene_cat_source_unavailable)
    val staleProtectedLabel = stringResource(R.string.hygiene_cat_stale_protected)

    pendingCleanup?.let { pending ->
        val bodyText = when (pending) {
            is PendingHygieneCleanup.Duplicates ->
                stringResource(R.string.hygiene_confirm_duplicates_body, pending.entries.size)
            is PendingHygieneCleanup.Missing ->
                stringResource(R.string.hygiene_confirm_missing_body, pending.entries.size)
            is PendingHygieneCleanup.StaleDownloads ->
                stringResource(
                    R.string.hygiene_confirm_stale_body,
                    pending.entries.size,
                    formatMegabytes(pending.entries.sumOf { it.bytes.coerceAtLeast(0L) }),
                )
        }
        val confirmDetails = when (pending) {
            is PendingHygieneCleanup.Duplicates -> pending.entries.take(5).map { entry ->
                val badge = if (entry.matchKind == DuplicateMatchKind.EXACT_URI) exactBadge else possibleBadge
                "${entry.title} · ${entry.playlistName}\n${formatDuplicateDetail(entry, badge, unknownDurationLabel)}"
            }
            else -> emptyList()
        }
        AlertDialog(
            onDismissRequest = { pendingCleanup = null },
            title = { Text(stringResource(R.string.hygiene_confirm_title), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(bodyText)
                    if (confirmDetails.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            confirmDetails.forEach { detail ->
                                Text(
                                    text = "• $detail",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCleanup = null }) {
                    Text(stringResource(R.string.hygiene_cancel_action))
                }
            },
            confirmButton = {
                Button(
                    enabled = !cleaning && !submittedForReport && pending.scanGeneration == report?.scanGeneration,
                    onClick = {
                        if (cleaning || submittedForReport || pending.scanGeneration != report?.scanGeneration) {
                            pendingCleanup = null
                            return@Button
                        }
                        submittedForReport = true
                        pendingCleanup = null
                        when (pending) {
                            is PendingHygieneCleanup.Duplicates -> onCleanDuplicates(pending.entries)
                            is PendingHygieneCleanup.Missing -> onPruneMissing(pending.entries)
                            is PendingHygieneCleanup.StaleDownloads -> onCleanStaleDownloads(pending.entries)
                        }
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.hygiene_confirm_action), fontWeight = FontWeight.Bold)
                }
            },
        )
    }

        val dupRows = remember(report, exactBadge, possibleBadge, unknownDurationLabel, exactHeader, possibleHeader) {
            if (report == null) emptyList()
            else buildList {
                report.exactDuplicatePlaylistTracks.forEachIndexed { idx, entry ->
                    add(
                        SelectableHygieneRow(
                            id = "${entry.playlistId}:${entry.itemKey}",
                            label = "${entry.title} · ${entry.playlistName}",
                            detail = formatDuplicateDetail(entry, exactBadge, unknownDurationLabel),
                            sectionHeader = if (idx == 0) exactHeader else null,
                        ),
                    )
                }
                report.possibleDuplicatePlaylistTracks.forEachIndexed { idx, entry ->
                    add(
                        SelectableHygieneRow(
                            id = "${entry.playlistId}:${entry.itemKey}",
                            label = "${entry.title} · ${entry.playlistName}",
                            detail = formatDuplicateDetail(entry, possibleBadge, unknownDurationLabel),
                            sectionHeader = if (idx == 0) possibleHeader else null,
                        ),
                    )
                }
            }
        }
        val verifiedMissing = remember(report) {
            report?.missingPlaylistEntries?.filter { it.presence == UriPresence.MISSING }.orEmpty()
        }
        val missingRows = remember(verifiedMissing) {
            verifiedMissing.map {
                SelectableHygieneRow("${it.playlistId}:${it.itemKey}", "${it.title} · ${it.playlistName}")
            }
        }
        val staleRows = remember(report) {
            report?.staleDownloads?.map {
                SelectableHygieneRow(it.trackId, "${it.title} · ${formatMegabytes(it.bytes)} (${it.ageDays}d)")
            }.orEmpty()
        }

        val dupSubtitle = when {
            report == null -> cleanLabel
            report.scanHealth.playlists != HygieneSourceHealth.OK -> sourceUnavailableLabel
            report.duplicatePlaylistTracks.isEmpty() -> cleanLabel
            report.exactDuplicatePlaylistTracks.isNotEmpty() && report.possibleDuplicatePlaylistTracks.isNotEmpty() ->
                stringResource(
                    R.string.hygiene_cat_duplicates_split,
                    report.exactDuplicatePlaylistTracks.size,
                    report.possibleDuplicatePlaylistTracks.size,
                )
            report.exactDuplicatePlaylistTracks.isNotEmpty() ->
                stringResource(R.string.hygiene_cat_duplicates_count, report.exactDuplicatePlaylistTracks.size)
            else ->
                stringResource(R.string.hygiene_cat_possible_duplicates_count, report.possibleDuplicatePlaylistTracks.size)
        }

        val missingSubtitle = when {
            report == null -> cleanLabel
            report.scanHealth.playlists != HygieneSourceHealth.OK -> sourceUnavailableLabel
            verifiedMissing.isEmpty() -> cleanLabel
            else -> stringResource(R.string.hygiene_cat_missing_count, verifiedMissing.size)
        }

        val staleSubtitle = when {
            report == null -> cleanLabel
            !report.scanHealth.staleEvidenceTrusted -> staleProtectedLabel
            report.staleDownloads.isEmpty() -> cleanLabel
            else -> stringResource(
                R.string.hygiene_cat_stale_count,
                report.staleDownloads.size,
                formatMegabytes(report.reclaimableBytes),
            )
        }

    ImmersivePage(
        title = stringResource(R.string.hygiene_title),
        onBack = onBack,
    ) {
        item(key = "hygiene:hero") {
            val heroContainer = when {
                isIncomplete -> scheme.errorContainer
                isClean -> scheme.primaryContainer
                else -> scheme.tertiaryContainer
            }
            val contentColor = when {
                isIncomplete -> scheme.onErrorContainer
                isClean -> scheme.onPrimaryContainer
                else -> scheme.onTertiaryContainer
            }
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = heroContainer,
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
                        Surface(
                            shape = heroShape,
                            color = contentColor.copy(alpha = 0.14f),
                            modifier = Modifier.size(56.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    isIncomplete -> Icons.Rounded.WarningAmber
                                    isClean -> Icons.Rounded.CheckCircle
                                    else -> Icons.Rounded.CleaningServices
                                },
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
                                    isIncomplete -> stringResource(R.string.hygiene_hero_incomplete)
                                    isClean -> stringResource(R.string.hygiene_hero_clean)
                                    else -> stringResource(R.string.hygiene_hero_issues, report.totalIssues)
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = contentColor,
                            )
                            if (report != null) {
                                Text(
                                    text = if (isIncomplete) {
                                        stringResource(R.string.hygiene_hero_incomplete_summary)
                                    } else {
                                        stringResource(
                                            R.string.hygiene_hero_summary,
                                            report.healthScore,
                                            formatMegabytes(report.reclaimableBytes),
                                        )
                                    },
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
                            text = stringResource(
                                if (isIncomplete) R.string.hygiene_retry_scan_button else R.string.hygiene_rescan_button,
                            ),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        if (report != null && isIncomplete) {
            item(key = "hygiene:incomplete-warning") {
                val health = report.scanHealth
                val detailRes = when {
                    health.localMedia == HygieneSourceHealth.PERMISSION_DENIED &&
                        health.playlists == HygieneSourceHealth.OK &&
                        (health.offlineIndex == HygieneSourceHealth.OK || health.offlineIndex == HygieneSourceHealth.SKIPPED) &&
                        (health.listenHistory == HygieneSourceHealth.OK || health.listenHistory == HygieneSourceHealth.SKIPPED) ->
                        R.string.hygiene_incomplete_playlist_only
                    health.listenHistory != HygieneSourceHealth.OK && health.listenHistory != HygieneSourceHealth.SKIPPED ->
                        R.string.hygiene_incomplete_history_unhealthy
                    else -> R.string.hygiene_incomplete_generic
                }
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = scheme.error,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = stringResource(R.string.hygiene_incomplete_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                            )
                        }
                        Text(
                            text = stringResource(detailRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (cleaning || cleanupProgress != null) {
            item(key = "hygiene:progress") {
                val (done, total) = cleanupProgress ?: (0 to 0)
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = scheme.secondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.hygiene_confirm_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSecondaryContainer,
                            )
                            if (total > 0) {
                                Text(
                                    text = "$done / $total",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onSecondaryContainer,
                                )
                            }
                        }
                        if (total > 0) {
                            LinearProgressIndicator(
                                progress = { (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }

        if (report != null) {
            hygieneLazyCategorySection(
                sectionKey = "hygiene:duplicates",
                icon = Icons.Rounded.LibraryMusic,
                title = dupTitle,
                subtitle = dupSubtitle,
                selectableRows = dupRows,
                isRowSelected = { it in selectedDupIds },
                onToggleRow = { id ->
                    selectedDupIds = if (id in selectedDupIds) selectedDupIds - id else selectedDupIds + id
                },
                actionLabel = {
                    if (report.duplicatePlaylistTracks.isNotEmpty()) {
                        val count = report.duplicatePlaylistTracks.count { "${it.playlistId}:${it.itemKey}" in selectedDupIds }
                        stringResource(R.string.hygiene_action_remove_duplicates, count)
                    } else null
                },
                actionEnabled = {
                    val hasSelection = report.duplicatePlaylistTracks.any { "${it.playlistId}:${it.itemKey}" in selectedDupIds }
                    hasSelection && !cleaning && !submittedForReport
                },
                onAction = {
                    val chosen = report.duplicatePlaylistTracks.filter { "${it.playlistId}:${it.itemKey}" in selectedDupIds }
                    if (chosen.isNotEmpty() && !cleaning && !submittedForReport) {
                        pendingCleanup = PendingHygieneCleanup.Duplicates(chosen, report.scanGeneration)
                    }
                },
            )

            hygieneLazyCategorySection(
                sectionKey = "hygiene:missing",
                icon = Icons.Rounded.BrokenImage,
                title = missingTitle,
                subtitle = missingSubtitle,
                selectableRows = missingRows,
                isRowSelected = { it in selectedMissingIds },
                onToggleRow = { id ->
                    selectedMissingIds = if (id in selectedMissingIds) selectedMissingIds - id else selectedMissingIds + id
                },
                actionLabel = {
                    if (verifiedMissing.isNotEmpty()) {
                        val count = verifiedMissing.count { "${it.playlistId}:${it.itemKey}" in selectedMissingIds }
                        stringResource(R.string.hygiene_action_prune_missing, count)
                    } else null
                },
                actionEnabled = {
                    val hasSelection = verifiedMissing.any { "${it.playlistId}:${it.itemKey}" in selectedMissingIds }
                    hasSelection && !cleaning && !submittedForReport
                },
                onAction = {
                    val chosen = verifiedMissing.filter { "${it.playlistId}:${it.itemKey}" in selectedMissingIds }
                    if (chosen.isNotEmpty() && !cleaning && !submittedForReport) {
                        pendingCleanup = PendingHygieneCleanup.Missing(chosen, report.scanGeneration)
                    }
                },
            )

            if (!isGuest) {
                hygieneLazyCategorySection(
                    sectionKey = "hygiene:stale",
                    icon = Icons.Rounded.DeleteSweep,
                    title = staleTitle,
                    subtitle = staleSubtitle,
                    selectableRows = staleRows,
                    isRowSelected = { it in selectedStaleIds },
                    onToggleRow = { id ->
                        selectedStaleIds = if (id in selectedStaleIds) selectedStaleIds - id else selectedStaleIds + id
                    },
                    actionLabel = {
                        if (report.staleDownloads.isNotEmpty() && report.scanHealth.staleEvidenceTrusted) {
                            val chosen = report.staleDownloads.filter { it.trackId in selectedStaleIds }
                            val chosenBytes = chosen.sumOf { it.bytes.coerceAtLeast(0L) }
                            stringResource(R.string.hygiene_action_free_storage, chosen.size, formatMegabytes(chosenBytes))
                        } else null
                    },
                    actionEnabled = {
                        val hasSelection = report.staleDownloads.any { it.trackId in selectedStaleIds }
                        hasSelection && report.scanHealth.staleEvidenceTrusted && !cleaning && !submittedForReport
                    },
                    onAction = {
                        val chosen = report.staleDownloads.filter { it.trackId in selectedStaleIds }
                        if (chosen.isNotEmpty() && report.scanHealth.staleEvidenceTrusted && !cleaning && !submittedForReport) {
                            pendingCleanup = PendingHygieneCleanup.StaleDownloads(chosen, report.scanGeneration)
                        }
                    },
                )
            }

            item(key = "hygiene:local-dupes") {
                HygieneCategoryCard(
                    icon = Icons.Rounded.FolderCopy,
                    title = stringResource(R.string.hygiene_cat_local_dupes),
                    subtitle = when {
                        report.scanHealth.localMedia == HygieneSourceHealth.PERMISSION_DENIED ->
                            stringResource(R.string.hygiene_cat_media_permission_denied)
                        report.scanHealth.localMedia != HygieneSourceHealth.OK ->
                            stringResource(R.string.hygiene_cat_source_unavailable)
                        report.duplicateLocalFiles.isEmpty() ->
                            stringResource(R.string.hygiene_cat_clean)
                        else ->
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

/**
 * Hoists selectable hygiene rows directly into [LazyListScope] items so large libraries (hundreds
 * or thousands of candidates) compose lazily without measuring every row upfront on the UI thread.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun LazyListScope.hygieneLazyCategorySection(
    sectionKey: String,
    icon: ImageVector,
    title: String,
    subtitle: String,
    selectableRows: List<SelectableHygieneRow>,
    isRowSelected: (String) -> Boolean,
    onToggleRow: (String) -> Unit,
    actionLabel: @Composable () -> String?,
    actionEnabled: () -> Boolean,
    onAction: () -> Unit,
) {
    if (selectableRows.isEmpty()) {
        item(key = sectionKey) {
            HygieneCategoryCard(
                icon = icon,
                title = title,
                subtitle = subtitle,
                actionLabel = null,
                onAction = {},
            )
        }
        return
    }

    item(key = "$sectionKey:header") {
        val scheme = MaterialTheme.colorScheme
        val badgeShape = MaterialShapes.Pill.toShape()
        Surface(
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 0.dp, bottomEnd = 0.dp),
            color = scheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Immersive.Gutter, end = Immersive.Gutter, top = 6.dp),
        ) {
            Row(
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 10.dp),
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
        }
    }

    items(
        items = selectableRows,
        key = { "$sectionKey:row:${it.id}" },
    ) { row ->
        val scheme = MaterialTheme.colorScheme
        val checked = isRowSelected(row.id)
        Surface(
            color = scheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Immersive.Gutter),
        ) {
            Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                if (row.sectionHeader != null) {
                    Text(
                        text = row.sectionHeader,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.primary,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onToggleRow(row.id) }
                        .padding(vertical = 2.dp),
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { onToggleRow(row.id) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = row.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurface.copy(alpha = if (checked) 0.92f else 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (row.detail != null) {
                            Text(
                                text = row.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    item(key = "$sectionKey:footer") {
        val scheme = MaterialTheme.colorScheme
        val interaction = remember { MutableInteractionSource() }
        val label = actionLabel()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Immersive.Gutter, end = Immersive.Gutter, bottom = 6.dp)
                .background(
                    color = scheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 26.dp, bottomEnd = 26.dp),
                )
                .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 18.dp),
        ) {
            if (label != null) {
                val enabled = actionEnabled()
                Button(
                    onClick = onAction,
                    enabled = enabled,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                    interactionSource = interaction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .expressivePress(interaction, enabled = enabled),
                ) {
                    Text(label, fontWeight = FontWeight.Bold)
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
    previewLines: List<String> = emptyList(),
    selectableRows: List<SelectableHygieneRow> = emptyList(),
    selectedIds: Set<String> = emptySet(),
    onToggleRow: (String) -> Unit = {},
    actionLabel: String?,
    actionEnabled: Boolean = true,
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

            if (selectableRows.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    selectableRows.forEach { row ->
                        if (row.sectionHeader != null) {
                            Text(
                                text = row.sectionHeader,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = scheme.primary,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                            )
                        }
                        val checked = row.id in selectedIds
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onToggleRow(row.id) }
                                .padding(vertical = 2.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onToggleRow(row.id) },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurface.copy(alpha = if (checked) 0.92f else 0.72f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (row.detail != null) {
                                    Text(
                                        text = row.detail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (previewLines.isNotEmpty()) {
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
                    enabled = actionEnabled,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                    interactionSource = interaction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp),
                ) {
                    Text(actionLabel, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun formatDuplicateDetail(
    entry: DuplicatePlaylistEntry,
    badge: String,
    unknownDurationLabel: String,
): String {
    val parts = buildList {
        add(badge)
        add("#${entry.occurrenceIndex}")
        if (entry.album.isNotBlank()) add(entry.album)
        if (entry.sourceLabel.isNotBlank()) add(entry.sourceLabel)
        add(formatDuration(entry.durationMs, unknownDurationLabel))
    }
    return parts.joinToString(" · ")
}

private fun formatDuration(durationMs: Long, unknownLabel: String): String {
    if (durationMs <= 0L) return unknownLabel
    val totalSeconds = durationMs / 1000L
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun formatMegabytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
