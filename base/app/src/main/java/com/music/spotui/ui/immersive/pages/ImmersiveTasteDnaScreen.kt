package com.music.spotui.ui.immersive.pages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.ai.MatchHeadline
import com.music.spotui.data.ai.TasteDnaEngine
import com.music.spotui.data.ai.TasteDnaLoadKey
import com.music.spotui.data.ai.TasteDnaProfile
import com.music.spotui.data.ai.TasteDnaSessionKey
import com.music.spotui.data.ai.TasteMatchResult
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.di.SessionActions
import com.music.spotui.ui.components.TasteDnaShareCard
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.expressivePress
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun formatExportDisclosure(
    context: Context,
    export: com.music.spotui.data.ai.TasteDnaExport,
): String? {
    val textTrimmed = export.trimmedNickname || export.trimmedArchetype
    return when {
        export.omittedArtistCount == 1 && textTrimmed ->
            context.getString(R.string.taste_dna_export_reduced_artist_one_and_text)
        export.omittedArtistCount > 1 && textTrimmed ->
            context.getString(R.string.taste_dna_export_reduced_artists_and_text, export.omittedArtistCount)
        export.omittedArtistCount == 1 ->
            context.getString(R.string.taste_dna_export_reduced_artist_one)
        export.omittedArtistCount > 1 ->
            context.getString(R.string.taste_dna_export_reduced_artists, export.omittedArtistCount)
        textTrimmed ->
            context.getString(R.string.taste_dna_export_reduced_text)
        else -> null
    }
}

@Composable
fun ImmersiveTasteDnaScreen(
    navController: NavController,
    isGuest: Boolean = false,
) {
    ImmersiveTasteDnaScreenHost(
        onBack = { navController.popBackStack() },
        isGuest = isGuest,
    )
}

@Composable
internal fun ImmersiveTasteDnaScreenHost(
    onBack: () -> Unit,
    isGuest: Boolean = false,
    sessionGenerationOverride: Long? = null,
    historyRevisionOverride: Long? = null,
    ownerKeyOverride: String? = null,
    hasAudioPermissionOverride: Boolean? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    historyLoader: suspend (Boolean) -> List<ListenHistory.Listen> = { guest ->
        runCatching { if (guest) ListenHistory.allGuest() else ListenHistory.all() }.getOrDefault(emptyList())
    },
    resolutionContextLoader: (suspend (Boolean, Boolean) -> com.music.spotui.data.local.TrackIdentity.ResolutionContext)? = null,
    resolvedFeatureLookup: ((ListenHistory.Listen, com.music.spotui.data.local.LocalTrack?) -> com.music.spotui.data.ai.AudioProfile?)? = null,
    renderQr: suspend (String) -> Bitmap? = { code ->
        TasteDnaShareCard.renderQrBitmapAsync(code, 512, dispatcher = computeDispatcher)
    },
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var liveHasAudioPermission by remember { mutableStateOf(LocalMusic.hasPermission(ctx)) }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, ctx) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                liveHasAudioPermission = LocalMusic.hasPermission(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val hasAudioPermission = hasAudioPermissionOverride ?: liveHasAudioPermission
    val liveRevision by ListenHistory.revision.collectAsState()
    val liveSessionGen by SessionActions.generationState.collectAsState()
    val sessionGen = sessionGenerationOverride ?: liveSessionGen
    val historyRev = historyRevisionOverride ?: liveRevision
    val ownerKey = ownerKeyOverride ?: if (isGuest) {
        "guest"
    } else {
        // Observe Compose-backed ProfileCache.name so cold-start profile completion recomposes ownerKey.
        @Suppress("UNUSED_VARIABLE")
        val observedProfileName = ProfileCache.name
        ProfileCache.verifiedAccountKey() ?: ProfileCache.id.orEmpty()
    }
    val sessionKey = TasteDnaSessionKey(
        isGuest = isGuest,
        ownerKey = ownerKey,
        sessionGeneration = sessionGen,
    )
    val loadKey = TasteDnaLoadKey(
        sessionKey = sessionKey,
        historyRevision = historyRev,
        hasAudioPermission = hasAudioPermission,
    )

    var nickname by rememberSaveable(sessionKey.isGuest, sessionKey.ownerKey, sessionKey.sessionGeneration) {
        mutableStateOf("")
    }
    var nicknameEdited by rememberSaveable(sessionKey.isGuest, sessionKey.ownerKey, sessionKey.sessionGeneration) {
        mutableStateOf(false)
    }
    var baseProfile by remember(sessionKey) { mutableStateOf(TasteDnaEngine.cachedFor(loadKey)) }
    var friendCodeInput by rememberSaveable(sessionKey.isGuest, sessionKey.ownerKey, sessionKey.sessionGeneration) {
        mutableStateOf("")
    }
    var matchResult by remember(sessionKey) { mutableStateOf<TasteMatchResult?>(null) }
    var errorMessage by remember(sessionKey) { mutableStateOf<String?>(null) }
    var qrState by remember(sessionKey) { mutableStateOf<Pair<String, Bitmap>?>(null) }
    var qrRequestSeq by remember(sessionKey) { mutableLongStateOf(0L) }

    // Load persisted nickname off the UI thread once per session unless the user already typed.
    LaunchedEffect(sessionKey) {
        if (!nicknameEdited) {
            val saved = withContext(ioDispatcher) { TasteDnaEngine.savedNickname(ctx) }
            if (isActive && !nicknameEdited) {
                nickname = saved
            }
        }
    }

    // Load listen history & local canonical-ID map once per (sessionKey, historyRevision, hasAudioPermission)
    // on IO and aggregate on Default. Never re-runs on nickname keystrokes (BUG-028, BUG-032).
    LaunchedEffect(loadKey) {
        val loaded = TasteDnaEngine.loadForSession(
            key = loadKey,
            context = ctx,
            ioDispatcher = ioDispatcher,
            computeDispatcher = computeDispatcher,
            historyLoader = historyLoader,
            resolutionContextLoader = resolutionContextLoader
                ?: { guest, hasPerm -> TasteDnaEngine.buildResolutionContext(ctx, guest, hasPerm) },
            resolvedFeatureLookup = resolvedFeatureLookup,
        )
        if (isActive) {
            baseProfile = loaded
        }
    }

    // Typing into the nickname field only copies the nickname field (zero history load / aggregation).
    val profile = remember(baseProfile, nickname, isGuest) {
        baseProfile?.let { TasteDnaEngine.withNickname(it, nickname, isGuest) }
    }
    val export = remember(profile) { profile?.let { TasteDnaEngine.encodeDetailed(it) } }
    val myCode = export?.code.orEmpty()
    val exportDisclosure = remember(export) { export?.let { formatExportDisclosure(ctx, it) } }

    val latestCode by rememberUpdatedState(myCode)
    val latestSessionKey by rememberUpdatedState(sessionKey)

    // Generate QR bitmap off the UI thread, cancelling superseded renders and publishing latest only.
    LaunchedEffect(sessionKey, myCode) {
        if (myCode.isEmpty()) {
            qrState = null
            return@LaunchedEffect
        }
        if (qrState?.first == myCode) return@LaunchedEffect
        val targetCode = myCode
        val targetSession = sessionKey
        val reqId = ++qrRequestSeq
        val bmp = renderQr(targetCode)
        if (isActive && reqId == qrRequestSeq && targetCode == latestCode && targetSession == latestSessionKey) {
            qrState = bmp?.let { targetCode to it }
        } else if (bmp != null && qrState?.second !== bmp) {
            bmp.recycle()
        }
    }

    val currentQrBitmap = qrState?.takeIf { it.first == myCode }?.second

    if (profile == null || export == null) {
        ImmersivePage(
            title = stringResource(R.string.taste_dna_title),
            onBack = onBack,
        ) {
            item(key = "dna:loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 72.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
        }
        return
    }

    fun compareCode(raw: String) {
        val decoded = TasteDnaEngine.decode(raw)
        if (decoded == null) {
            errorMessage = ctx.getString(R.string.taste_dna_invalid_code)
            matchResult = null
        } else {
            errorMessage = null
            matchResult = TasteDnaEngine.compareDna(profile, decoded)
        }
    }

    ImmersiveTasteDnaContent(
        profile = export.exportedProfile,
        myCode = myCode,
        nickname = nickname,
        friendCodeInput = friendCodeInput,
        matchResult = matchResult,
        errorMessage = errorMessage,
        qrBitmap = currentQrBitmap,
        exportDisclosure = exportDisclosure,
        onBack = onBack,
        onNicknameChange = {
            val capped = TasteDnaEngine.limitNickname(it)
            nicknameEdited = true
            nickname = capped
            scope.launch(ioDispatcher) { TasteDnaEngine.saveNickname(ctx, capped) }
        },
        onCopyCode = {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Taste DNA", myCode))
            Toast.makeText(ctx, ctx.getString(R.string.taste_dna_copied_toast), Toast.LENGTH_SHORT).show()
        },
        onShareDna = {
            scope.launch {
                TasteDnaShareCard.shareDna(ctx, export.exportedProfile, myCode, ctx.getString(R.string.taste_dna_title))
            }
        },
        onFriendCodeChange = { friendCodeInput = it },
        onCompareFriendCode = { compareCode(friendCodeInput) },
        onScanFriendQr = {
            runCatching {
                com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(ctx)
                    .startScan()
                    .addOnSuccessListener { barcode ->
                        val raw = barcode.rawValue.orEmpty()
                        if (raw.isNotBlank()) {
                            friendCodeInput = raw
                            compareCode(raw)
                        }
                    }
                    .addOnFailureListener {
                        Toast.makeText(ctx, ctx.getString(R.string.taste_dna_scanner_unavailable), Toast.LENGTH_SHORT).show()
                    }
            }.onFailure {
                Toast.makeText(ctx, ctx.getString(R.string.taste_dna_scanner_unavailable), Toast.LENGTH_SHORT).show()
            }
        },
        onShareMatch = { match ->
            scope.launch {
                TasteDnaShareCard.shareMatch(ctx, profile, match, ctx.getString(R.string.taste_dna_tab_match))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ImmersiveTasteDnaContent(
    profile: TasteDnaProfile,
    myCode: String,
    nickname: String,
    friendCodeInput: String,
    matchResult: TasteMatchResult?,
    errorMessage: String?,
    onBack: () -> Unit,
    onNicknameChange: (String) -> Unit,
    onCopyCode: () -> Unit,
    onShareDna: () -> Unit,
    onFriendCodeChange: (String) -> Unit,
    onCompareFriendCode: () -> Unit,
    onScanFriendQr: () -> Unit,
    onShareMatch: (TasteMatchResult) -> Unit,
    qrBitmap: Bitmap? = null,
    exportDisclosure: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val flowerShape = MaterialShapes.Flower.toShape()
    val medallionShape = MaterialShapes.Cookie12Sided.toShape()

    ImmersivePage(
        title = stringResource(R.string.taste_dna_title),
        onBack = onBack,
    ) {
        item(key = "dna:tabs") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                listOf(
                    0 to R.string.taste_dna_tab_my_dna,
                    1 to R.string.taste_dna_tab_match,
                ).forEach { (idx, labelRes) ->
                    val selected = tab == idx
                    val interaction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = { tab = idx },
                        shape = RoundedCornerShape(if (selected) 18.dp else 999.dp),
                        color = if (selected) scheme.primary else scheme.surfaceContainerHigh,
                        interactionSource = interaction,
                        modifier = Modifier
                            .weight(1f)
                            .expressivePress(interaction),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = if (idx == 0) Icons.Rounded.QrCode2 else Icons.Rounded.Groups,
                                contentDescription = null,
                                tint = if (selected) scheme.onPrimary else scheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) scheme.onPrimary else scheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        if (tab == 0) {
            item(key = "dna:hero") {
                Surface(
                    shape = RoundedCornerShape(30.dp),
                    color = scheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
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
                                shape = flowerShape,
                                color = scheme.onPrimaryContainer.copy(alpha = 0.14f),
                                modifier = Modifier.size(64.dp),
                            ) {
                                ListeningClockRing(
                                    quadrants = profile.clockQuadrants,
                                    accent = scheme.onPrimaryContainer,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.taste_dna_eyebrow),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onPrimaryContainer.copy(alpha = 0.78f),
                                )
                                Text(
                                    text = profile.archetype,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = scheme.onPrimaryContainer,
                                )
                                Text(
                                    text = if (profile.avgBpm != null) {
                                        stringResource(
                                            R.string.taste_dna_metrics_line,
                                            profile.explorerScore,
                                            profile.avgBpm,
                                            profile.totalListens,
                                        )
                                    } else {
                                        stringResource(
                                            R.string.taste_dna_metrics_line_no_bpm,
                                            profile.explorerScore,
                                            profile.totalListens,
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onPrimaryContainer.copy(alpha = 0.84f),
                                )
                            }
                        }

                        if (profile.topArtists.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                profile.topArtists.take(6).forEach { artist ->
                                    Surface(
                                        shape = CircleShape,
                                        color = scheme.surfaceContainerLowest.copy(alpha = 0.85f),
                                    ) {
                                        Text(
                                            text = artist.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = scheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "dna:qr-card") {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        OutlinedTextField(
                            value = nickname,
                            onValueChange = onNicknameChange,
                            singleLine = true,
                            label = { Text(stringResource(R.string.taste_dna_nickname_label)) },
                            placeholder = { Text(profile.nickname) },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = Color.White,
                            modifier = Modifier
                                .size(220.dp)
                                .padding(4.dp),
                        ) {
                            if (qrBitmap != null) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.taste_dna_qr_cd),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .padding(14.dp),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.taste_dna_qr_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (!exportDisclosure.isNullOrBlank()) {
                            Text(
                                text = exportDisclosure,
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.primary,
                                textAlign = TextAlign.Center,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val copyInteraction = remember { MutableInteractionSource() }
                            val shareInteraction = remember { MutableInteractionSource() }
                            FilledTonalButton(
                                onClick = onCopyCode,
                                shape = CircleShape,
                                interactionSource = copyInteraction,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .expressivePress(copyInteraction),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.taste_dna_copy_code), fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = onShareDna,
                                shape = CircleShape,
                                interactionSource = shareInteraction,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .expressivePress(shareInteraction),
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.taste_dna_share_card), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        } else {
            item(key = "dna:match-input") {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.taste_dna_match_prompt),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                        Button(
                            onClick = onScanFriendQr,
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.taste_dna_scan_qr), fontWeight = FontWeight.Bold)
                        }
                        OutlinedTextField(
                            value = friendCodeInput,
                            onValueChange = onFriendCodeChange,
                            label = { Text(stringResource(R.string.taste_dna_paste_label)) },
                            placeholder = { Text("DSTDNA1:…") },
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (errorMessage != null) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.error,
                            )
                        }
                        FilledTonalButton(
                            onClick = onCompareFriendCode,
                            enabled = friendCodeInput.isNotBlank(),
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp),
                        ) {
                            Text(stringResource(R.string.taste_dna_compare_button), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (matchResult != null) {
                item(key = "dna:match-result") {
                    val headlineText = when (matchResult.headlineKey) {
                        MatchHeadline.SOULMATES -> stringResource(R.string.taste_dna_headline_soulmates)
                        MatchHeadline.HIGH_SYNC -> stringResource(R.string.taste_dna_headline_high)
                        MatchHeadline.SHARED_GROOVE -> stringResource(R.string.taste_dna_headline_groove)
                        MatchHeadline.FRESH_DISCOVERY -> stringResource(R.string.taste_dna_headline_discovery)
                    }
                    Surface(
                        shape = RoundedCornerShape(30.dp),
                        color = scheme.tertiaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Surface(
                                    shape = medallionShape,
                                    color = scheme.primary,
                                    modifier = Modifier.size(76.dp),
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Text(
                                            text = "${matchResult.scorePercent}%",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = scheme.onPrimary,
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.taste_dna_match_with, matchResult.friendName),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = scheme.onTertiaryContainer.copy(alpha = 0.78f),
                                    )
                                    Text(
                                        text = headlineText,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = scheme.onTertiaryContainer,
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.taste_dna_match_breakdown,
                                            matchResult.artistOverlapPercent,
                                            matchResult.clockSimilarityPercent,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onTertiaryContainer.copy(alpha = 0.84f),
                                    )
                                }
                            }

                            if (matchResult.sharedArtists.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.taste_dna_shared_artists),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onTertiaryContainer,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    matchResult.sharedArtists.forEach { artist ->
                                        Surface(
                                            shape = CircleShape,
                                            color = scheme.surfaceContainerLowest.copy(alpha = 0.85f),
                                        ) {
                                            Text(
                                                text = artist,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = scheme.onSurface,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            if (matchResult.discoveriesFromFriend.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.taste_dna_discoveries, matchResult.friendName),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onTertiaryContainer,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    matchResult.discoveriesFromFriend.forEach { artist ->
                                        Surface(
                                            shape = CircleShape,
                                            color = scheme.onTertiaryContainer.copy(alpha = 0.14f),
                                        ) {
                                            Text(
                                                text = artist,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = scheme.onTertiaryContainer,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            Button(
                                onClick = { onShareMatch(matchResult) },
                                shape = CircleShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp),
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.taste_dna_share_match), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningClockRing(
    quadrants: List<Int>,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = 7f
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val alphas = listOf(0.95f, 0.72f, 0.50f, 0.30f)
        var start = -90f
        quadrants.take(4).forEachIndexed { idx, share ->
            val sweep = (share.coerceAtLeast(4) / 100f) * 340f
            drawArc(
                color = accent.copy(alpha = alphas[idx]),
                startAngle = start,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke),
            )
            start += sweep + 5f
        }
    }
}
