package com.music.spotui.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Ask
import app.myspoti.extensions.Setting
import app.myspoti.extensions.Store
import app.myspoti.extensions.StoreAction
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionUpdates
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.Grants
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * "by <author> · repository by <owner>": the manifest's author is the package's own claim, so it
 * is never shown alone as if verified (a package from a file or an address is "not verified").
 */
@Composable
internal fun authorLine(author: String, repo: String?): String {
    val owner = repo?.let { app.myspoti.extensions.GitHubRepo.parse(it)?.owner }
    return if (owner != null) stringResource(R.string.update_author_owner, author, owner) else stringResource(R.string.update_author_unverified, author)
}

/** Updates from the repository are refused: its host ids changed (re-registered or transferred). */
@Composable
internal fun RepoChangedWarning() {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp)) {
        Text(stringResource(R.string.update_repo_changed_title), color = Warning, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.update_repo_changed_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Tags(tags: List<String>) {
    if (tags.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { ExtPill("#$it", AppMuted, tone(0xFF2A2A2A)) }
    }
}

/** An option of the extension (manifest `settings`) as text: what the user set, else its default. */
internal fun settingInitial(id: String, s: Setting): String {
    val stored = Extensions.settingValues(id)[s.key]
    return (stored?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() } ?: s.default)
        ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
}

/** Saves [v] as JSON, typed as the option is; a number that is not one saves nothing. */
internal fun saveSetting(id: String, s: Setting, v: String) {
    val json = when (s.type) {
        "toggle" -> JsonPrimitive(v == "true").toString()
        "number" -> v.toLongOrNull()?.let { JsonPrimitive(it).toString() } ?: v.toDoubleOrNull()?.let { JsonPrimitive(it).toString() }
        else -> JsonPrimitive(v).toString()
    }
    Extensions.setSetting(id, s.key, json)
}

/**
 * A setting as the editors it is shown with: itself, or for a per-network one
 * ([Setting.splitsByNetwork]) its Wi-Fi value (kept under its key) and its mobile data value (kept
 * under [Setting.cellKey], showing the Wi-Fi value until it is set, as `myspoti.settings.get` reads it).
 */
@Composable
internal fun networkEditors(id: String, s: Setting): List<Setting> {
    if (!s.splitsByNetwork) return listOf(s)
    val wifi = Extensions.settingValues(id)[s.key]?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() }
    return listOf(
        s.copy(label = stringResource(R.string.ext_setting_wifi, s.label)),
        s.copy(key = Setting.cellKey(s.key), label = stringResource(R.string.ext_setting_cell, s.label), default = wifi ?: s.default),
    )
}

// ── GitHub: the update card, report, rating ──

/** The toast after "Check for updates". */
internal fun checkResult(r: ExtensionUpdates.Result): Int = when (r) {
    ExtensionUpdates.Result.UP_TO_DATE, ExtensionUpdates.Result.NOT_FROM_GITHUB -> R.string.extension_check_up_to_date
    ExtensionUpdates.Result.APPLIED -> R.string.extension_check_applied
    ExtensionUpdates.Result.WAITING -> R.string.update_check_waiting
    ExtensionUpdates.Result.REPO_CHANGED -> R.string.update_check_repo_changed
    ExtensionUpdates.Result.NEEDS_OK -> R.string.extension_check_needs_ok
    ExtensionUpdates.Result.DECLINED -> R.string.extension_check_declined
    ExtensionUpdates.Result.SOURCE_GONE -> R.string.extension_source_gone
    ExtensionUpdates.Result.INCOMPATIBLE -> R.string.extension_check_incompatible
    ExtensionUpdates.Result.BLOCKED -> R.string.extension_check_blocked
    ExtensionUpdates.Result.FAILED -> R.string.extension_check_failed
}

/**
 * "Update needs your OK": a newer version asks what the user has not accepted. Only what changes
 * is listed, with its icon and the author's (new) reason, then the one tick before Accept; the
 * old version runs until then.
 * A protected surface, like the install prompt.
 */
@Composable
internal fun UpdateNeedsOk(name: String, from: String, p: com.music.spotui.extensions.PendingUpdate, onAccept: () -> Unit, onKeep: () -> Unit) {
    com.music.spotui.extensions.ProtectedSurfaceEffect(app.myspoti.extensions.ProtectedSurface.INSTALL)
    val critical = p.changes.any { it.critical }
    val tint = if (critical) Warning else AppAccent
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.10f)).padding(12.dp)) {
        // Only the code changed (in a package holding powerful rights): Update / Not now, no risk tick.
        val codeOnly = p.changes.all { it.kind == app.myspoti.extensions.Change.Kind.CODE }
        val code = p.changes.firstOrNull { it.kind == app.myspoti.extensions.Change.Kind.CODE }
        if (codeOnly && code != null) {
            Text(stringResource(R.string.update_code_title, name, code.added + code.removed, code.added, code.removed), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.update_code_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        } else {
            Text(stringResource(R.string.extension_update_needs_ok, from, p.kept.version), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.extension_update_needs_ok_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        }
        p.changes.forEach { c -> ChangeRow(c) }
        if (p.changelog.isNotBlank()) Text(p.changelog, color = AppMuted, fontSize = 12.sp, maxLines = 4, modifier = Modifier.padding(top = 4.dp))
        if (critical && !codeOnly) Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        var risk by remember(p) { mutableStateOf(false) }
        if (!codeOnly) RiskBox(risk) { risk = it }
        AcceptRow(
            accept = stringResource(if (codeOnly) R.string.update_code_update else R.string.extension_update_accept),
            enabled = risk || codeOnly,
            tint = tint,
            onAccept = onAccept,
            keep = stringResource(if (codeOnly) R.string.update_code_later else R.string.extension_update_keep),
            onKeep = onKeep,
        )
    }
}

/**
 * Accept as a filled button, there before the box is ticked (greyed, with what to tick), and the
 * other choice beside it. Reported: a greyed text-only Accept was not seen as a button at all.
 */
@Composable
private fun AcceptRow(accept: String, enabled: Boolean, tint: Color, onAccept: () -> Unit, keep: String? = null, onKeep: () -> Unit = {}) {
    if (!enabled) Text(stringResource(R.string.extension_accept_tick_first), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Button(
            onClick = onAccept,
            enabled = enabled,
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = tint, contentColor = Color.Black, disabledContainerColor = AppMuted.copy(alpha = 0.25f), disabledContentColor = AppText.copy(alpha = 0.6f)),
            modifier = Modifier.weight(1f),
        ) { Text(accept, fontWeight = FontWeight.SemiBold) }
        if (keep != null) androidx.compose.material3.OutlinedButton(onClick = onKeep, modifier = Modifier.weight(1f)) { Text(keep, color = AppText) }
    }
}

/**
 * An extension installed when the prompt let the user untick actions, and some were: it is paused
 * until the user accepts all it lists, once, with the same tick as the install prompt.
 */
@Composable
internal fun RefusedNeedsOk(refused: List<Ask>, onAccept: () -> Unit) {
    com.music.spotui.extensions.ProtectedSurfaceEffect(app.myspoti.extensions.ProtectedSurface.INSTALL)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp)) {
        Text(stringResource(R.string.extension_refused_title), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.extension_refused_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        refused.sortedByDescending { it.critical }.forEach { ActionRow(it) }
        if (refused.any { it.critical }) Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        var risk by remember { mutableStateOf(false) }
        RiskBox(risk) { risk = it }
        AcceptRow(stringResource(R.string.extension_update_accept), enabled = risk, tint = Warning, onAccept = onAccept)
    }
}

@Composable
private fun ChangeRow(c: app.myspoti.extensions.Change) {
    val action = c.action
    val ask = app.myspoti.extensions.Ask(if (c.kind == app.myspoti.extensions.Change.Kind.HOST && c.key == "*") app.myspoti.extensions.Action.NETWORK_ANY else action?.key ?: c.key,
        if (c.critical) app.myspoti.extensions.Level.CRITICAL else app.myspoti.extensions.Level.NORMAL, c.why, action = action)
    val label = action?.let { stringResource(com.music.spotui.extensions.askLabel(ask)) } ?: c.key
    val title = when (c.kind) {
        app.myspoti.extensions.Change.Kind.ACTION -> stringResource(R.string.extension_change_action, label)
        app.myspoti.extensions.Change.Kind.HOST -> stringResource(R.string.extension_change_host, if (c.key == "*") stringResource(R.string.extension_change_any_host) else c.key)
        app.myspoti.extensions.Change.Kind.WRITE -> stringResource(R.string.extension_change_write, c.key)
        app.myspoti.extensions.Change.Kind.EXCLUSIVE -> stringResource(R.string.extension_change_exclusive, label)
        app.myspoti.extensions.Change.Kind.WHY -> stringResource(R.string.extension_change_why, label)
        app.myspoti.extensions.Change.Kind.CODE -> stringResource(R.string.update_code_files, c.key.ifBlank { "main" } + " (+${c.added}/−${c.removed})")
        app.myspoti.extensions.Change.Kind.REPO -> stringResource(R.string.extension_change_repo, c.key, c.before)
        app.myspoti.extensions.Change.Kind.AUTHOR -> stringResource(R.string.extension_change_author, c.key, c.before)
        app.myspoti.extensions.Change.Kind.REPLACES -> stringResource(R.string.extension_change_replaces, c.key)
        app.myspoti.extensions.Change.Kind.CONFLICTS -> stringResource(R.string.extension_change_conflicts, c.key)
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        ActionTile(ask, 32.dp)
        Column(Modifier.padding(start = 10.dp)) {
            Text(title, color = if (c.critical) Warning else AppText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (c.why.isNotBlank()) Text("“${c.why}”", color = AppText, fontSize = 12.sp)
            if (c.kind == app.myspoti.extensions.Change.Kind.WHY && c.before.isNotBlank()) Text(stringResource(R.string.extension_change_was, c.before), color = AppMuted, fontSize = 11.sp)
        }
    }
}

/** 👍 / 👎 on the extension's ratings issue; hidden while the GitHub OAuth app is not set ([app.myspoti.extensions.GitHubAuth.enabled]). */
@Composable
internal fun RateButtons(repo: String) {
    if (!app.myspoti.extensions.GitHubAuth.enabled) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ratings by ExtensionStore.ratings.collectAsState()
    val signIn by ExtensionStore.signIn.collectAsState()
    if ((ratings[repo]?.issue ?: 0) <= 0) return
    fun rate(up: Boolean) = scope.launch {
        runCatching { ExtensionStore.rate(repo, up) }
            .onSuccess { android.widget.Toast.makeText(ctx, ctx.getString(R.string.extension_rated), android.widget.Toast.LENGTH_SHORT).show() }
            .onFailure { toastError(ctx, it) }
    }
    Row(Modifier.padding(horizontal = 12.dp)) {
        TextButton(onClick = { rate(true) }) { Text("👍  " + stringResource(R.string.extension_rate_up), color = AppAccent) }
        TextButton(onClick = { rate(false) }) { Text("👎  " + stringResource(R.string.extension_rate_down), color = AppMuted) }
    }
    signIn?.let { code ->
        AlertDialog(
            onDismissRequest = { ExtensionStore.signIn.value = null },
            containerColor = tone(0xFF282828),
            title = { Text(stringResource(R.string.extension_signin_title), color = AppText) },
            text = {
                Column {
                    Text(stringResource(R.string.extension_signin_body, code.verificationUri), color = AppMuted, fontSize = 13.sp)
                    Text(code.userCode, color = AppText, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 10.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUri))) } }) {
                    Text(stringResource(R.string.extension_signin_open), color = AppAccent)
                }
            },
            dismissButton = { TextButton(onClick = { ExtensionStore.signIn.value = null }) { Text(stringResource(R.string.extensions_cancel), color = AppText) } },
        )
    }
}
