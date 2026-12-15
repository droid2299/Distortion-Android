package com.music.spotui.ui.immersive.pages

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.local.BackupErrorCode
import com.music.spotui.data.local.BackupException
import com.music.spotui.data.local.BackupRestoreMode
import com.music.spotui.data.local.ListeningBackup
import com.music.spotui.data.local.LocalBackupSummary
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal data class BackupBannerState(
    val isError: Boolean,
    val message: String,
)

@Composable
internal fun ImmersiveBackupScreen(
    navController: NavController,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by rememberSaveable { mutableIntStateOf(0) }
    var restoreMode by rememberSaveable { mutableStateOf(BackupRestoreMode.MERGE) }
    var busy by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<BackupBannerState?>(null) }

    var pendingExportPassphrase by remember { mutableStateOf<String?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }

    val summary by produceState<LocalBackupSummary?>(null, isGuest, refreshTick) {
        value = withContext(Dispatchers.IO) { ListeningBackup.inspectLocalCounts(context, isGuest) }
    }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pass = pendingExportPassphrase
        pendingExportPassphrase = null
        if (uri == null || pass.isNullOrBlank()) return@rememberLauncherForActivityResult
        busy = true
        banner = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { ListeningBackup.exportToUri(context, uri, pass, isGuest) }
            }.onSuccess { exported ->
                banner = BackupBannerState(
                    isError = false,
                    message = context.getString(
                        R.string.backup_export_success,
                        exported.listenCount,
                        exported.localPlaylistCount,
                    ),
                )
            }.onFailure { err ->
                banner = BackupBannerState(isError = true, message = backupErrorMessage(context, err))
            }
            busy = false
        }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingImportUri = uri
        }
    }

    ImmersiveBackupContent(
        summary = summary,
        isGuest = isGuest,
        restoreMode = restoreMode,
        onSelectRestoreMode = { restoreMode = it },
        busy = busy,
        banner = banner,
        onBack = { navController.popBackStack() },
        onStartExport = { showExportDialog = true },
        onStartImport = { openDocLauncher.launch(arrayOf("*/*")) },
    )

    if (showExportDialog) {
        BackupPassphraseDialog(
            title = stringResource(R.string.backup_export_dialog_title),
            subtitle = stringResource(R.string.backup_export_dialog_subtitle),
            confirmLabel = stringResource(R.string.backup_export_button),
            requireConfirmation = true,
            onDismiss = { showExportDialog = false },
            onConfirm = { pass ->
                showExportDialog = false
                pendingExportPassphrase = pass
                val suffix = if (isGuest) "guest" else "account"
                val fileName = "distortion-$suffix-${LocalDate.now()}.distortion-backup"
                createDocLauncher.launch(fileName)
            },
        )
    }

    pendingImportUri?.let { uri ->
        BackupPassphraseDialog(
            title = stringResource(R.string.backup_import_dialog_title),
            subtitle = stringResource(R.string.backup_import_dialog_subtitle),
            confirmLabel = stringResource(R.string.backup_import_button),
            requireConfirmation = false,
            onDismiss = { pendingImportUri = null },
            onConfirm = { pass ->
                pendingImportUri = null
                busy = true
                banner = null
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            ListeningBackup.restoreFromUri(context, uri, pass, isGuest, restoreMode)
                        }
                    }.onSuccess { res ->
                        refreshTick++
                        banner = BackupBannerState(
                            isError = false,
                            message = context.getString(
                                R.string.backup_import_success,
                                res.listensInStore,
                                res.playlistsInStore,
                            ),
                        )
                    }.onFailure { err ->
                        banner = BackupBannerState(isError = true, message = backupErrorMessage(context, err))
                    }
                    busy = false
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveBackupContent(
    summary: LocalBackupSummary?,
    isGuest: Boolean,
    restoreMode: BackupRestoreMode,
    onSelectRestoreMode: (BackupRestoreMode) -> Unit,
    busy: Boolean,
    banner: BackupBannerState?,
    onBack: () -> Unit,
    onStartExport: () -> Unit,
    onStartImport: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduce = rememberReduceMotion()
    val exportInteraction = remember { MutableInteractionSource() }
    val importInteraction = remember { MutableInteractionSource() }

    ImmersivePage(
        title = stringResource(R.string.backup_title),
        onBack = onBack,
    ) {
        item(key = "backup:hero") {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = scheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = scheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(
                                if (isGuest) R.string.backup_scope_guest else R.string.backup_scope_account,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.backup_hero_title),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 26.sp,
                            lineHeight = 30.sp,
                        ),
                        color = scheme.onPrimaryContainer,
                    )
                    Text(
                        text = stringResource(R.string.backup_hero_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onPrimaryContainer.copy(alpha = 0.88f),
                    )
                }
            }
        }

        banner?.let { state ->
            item(key = "backup:banner") {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = if (state.isError) scheme.errorContainer else scheme.tertiaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (state.isError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (state.isError) scheme.onErrorContainer else scheme.onTertiaryContainer,
                        )
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (state.isError) scheme.onErrorContainer else scheme.onTertiaryContainer,
                        )
                    }
                }
            }
        }

        item(key = "backup:summary-header") {
            SectionHeader(stringResource(R.string.backup_summary_header))
        }

        item(key = "backup:summary-grid") {
            val s = summary
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BackupStatTile(
                    value = s?.listenCount?.toString() ?: "—",
                    label = stringResource(R.string.backup_stat_listens),
                    modifier = Modifier.weight(1f),
                )
                BackupStatTile(
                    value = s?.localPlaylistCount?.toString() ?: "—",
                    label = stringResource(R.string.backup_stat_playlists),
                    modifier = Modifier.weight(1f),
                )
                if (isGuest) {
                    BackupStatTile(
                        value = s?.savedBookmarkCount?.toString() ?: "—",
                        label = stringResource(R.string.backup_stat_saved),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "backup:actions-header") {
            SectionHeader(stringResource(R.string.backup_actions_header))
        }

        item(key = "backup:export-card") {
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
                    Text(
                        text = stringResource(R.string.backup_export_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.backup_export_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onStartExport,
                        enabled = !busy,
                        shape = CircleShape,
                        interactionSource = exportInteraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .expressivePress(exportInteraction),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = scheme.onPrimary,
                            )
                        } else {
                            Icon(Icons.Rounded.FileUpload, contentDescription = null)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.backup_export_button), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item(key = "backup:import-card") {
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
                    Text(
                        text = stringResource(R.string.backup_import_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.backup_import_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RestoreModePill(
                            title = stringResource(R.string.backup_mode_merge),
                            subtitle = stringResource(R.string.backup_mode_merge_detail),
                            selected = restoreMode == BackupRestoreMode.MERGE,
                            reduceMotion = reduce,
                            onClick = { onSelectRestoreMode(BackupRestoreMode.MERGE) },
                            modifier = Modifier.weight(1f),
                        )
                        RestoreModePill(
                            title = stringResource(R.string.backup_mode_replace),
                            subtitle = stringResource(R.string.backup_mode_replace_detail),
                            selected = restoreMode == BackupRestoreMode.REPLACE,
                            reduceMotion = reduce,
                            onClick = { onSelectRestoreMode(BackupRestoreMode.REPLACE) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    FilledTonalButton(
                        onClick = onStartImport,
                        enabled = !busy,
                        shape = CircleShape,
                        interactionSource = importInteraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .expressivePress(importInteraction),
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.backup_import_button), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item(key = "backup:privacy") {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = scheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = scheme.onSecondaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.backup_privacy_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSecondaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.backup_privacy_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSecondaryContainer.copy(alpha = 0.88f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupStatTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = scheme.surfaceContainer,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = scheme.primary,
                maxLines = 1,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RestoreModePill(
    title: String,
    subtitle: String,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val corner by animateDpAsState(
        targetValue = if (selected) 14.dp else 22.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "restore-mode-corner",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        label = "restore-mode-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        label = "restore-mode-fg",
    )
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = bg,
        interactionSource = interaction,
        modifier = modifier.expressivePress(interaction),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = fg)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = fg.copy(alpha = 0.78f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun BackupPassphraseDialog(
    title: String,
    subtitle: String,
    confirmLabel: String,
    requireConfirmation: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var passphrase by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }

    val tooShort = passphrase.trim().length < ListeningBackup.MIN_PASSPHRASE_LENGTH
    val mismatch = requireConfirmation && confirm.isNotEmpty() && passphrase.trim() != confirm.trim()
    val canSubmit = !tooShort && (!requireConfirmation || passphrase.trim() == confirm.trim())
    val transformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(stringResource(R.string.backup_passphrase_label)) },
                    singleLine = true,
                    visualTransformation = transformation,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { reveal = !reveal }) {
                            Icon(
                                if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.backup_toggle_passphrase_visibility),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (requireConfirmation) {
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = { confirm = it },
                        label = { Text(stringResource(R.string.backup_passphrase_confirm_label)) },
                        singleLine = true,
                        visualTransformation = transformation,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        isError = mismatch,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (passphrase.isNotEmpty() && tooShort) {
                    Text(
                        text = stringResource(R.string.backup_error_passphrase_short, ListeningBackup.MIN_PASSPHRASE_LENGTH),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (mismatch) {
                    Text(
                        text = stringResource(R.string.backup_error_passphrase_mismatch),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(passphrase.trim()) },
                enabled = canSubmit,
                shape = CircleShape,
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.add_to_playlist_button_cancel))
            }
        },
    )
}

private fun backupErrorMessage(context: android.content.Context, error: Throwable): String =
    when ((error as? BackupException)?.code) {
        BackupErrorCode.PASSPHRASE_TOO_SHORT ->
            context.getString(R.string.backup_error_passphrase_short, ListeningBackup.MIN_PASSPHRASE_LENGTH)
        BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED ->
            context.getString(R.string.backup_error_wrong_passphrase)
        BackupErrorCode.INVALID_FORMAT ->
            context.getString(R.string.backup_error_invalid_file)
        BackupErrorCode.SCOPE_MISMATCH ->
            context.getString(R.string.backup_error_scope_mismatch)
        BackupErrorCode.ACCOUNT_MISMATCH ->
            context.getString(R.string.backup_error_account_mismatch)
        BackupErrorCode.FILE_TOO_LARGE ->
            context.getString(R.string.backup_error_too_large)
        BackupErrorCode.IO_ERROR, null ->
            context.getString(R.string.backup_error_io)
    }
