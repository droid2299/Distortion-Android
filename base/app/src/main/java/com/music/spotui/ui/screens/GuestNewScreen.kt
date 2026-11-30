package com.music.spotui.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.myspoti.api.Album
import app.myspoti.engine.R
import com.music.spotui.data.catalogue.CatalogueEntry
import com.music.spotui.data.catalogue.GuestRelease
import com.music.spotui.data.catalogue.PublicCatalogueSession
import com.music.spotui.data.catalogue.guestRecentReleases
import com.music.spotui.data.local.GuestListening
import com.music.spotui.di.LocalPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.ImmersiveSpotlightCard
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.immersive.pages.ImmersivePage
import com.music.spotui.ui.theme.AppSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.time.LocalDate

@Composable
fun GuestNewScreen(onLogin: () -> Unit, onSearch: () -> Unit, onExtensions: () -> Unit = {}) {
    val history by GuestListening.recent.collectAsState()
    var selected by remember { mutableStateOf<CatalogueEntry?>(null) }
    val active = selected
    if (active != null) {
        GuestCatalogueScreen(onLogin, initialEntry = active, onInitialBack = { selected = null }, onExtensions = onExtensions)
    } else {
        // Only catalogue tracks have an artist identity we can reliably look up.
        val trackIds = history.map(LocalPlayer::spotifyIdOf).filter { Regex("[A-Za-z0-9]{22}").matches(it) }.distinct().take(5)
        GuestNewFeed(trackIds, onSearch, onOpen = { selected = it })
    }
}

@Composable
private fun GuestNewFeed(trackIds: List<String>, onSearch: () -> Unit, onOpen: (CatalogueEntry) -> Unit) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    val created = remember(attempt, trackIds.isNotEmpty()) {
        if (trackIds.isEmpty()) null else runCatching { PublicCatalogueSession(context) }
    }
    val session = created?.getOrNull()
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var releases by remember { mutableStateOf<List<GuestRelease>>(emptyList()) }

    LaunchedEffect(session, trackIds) {
        releases = emptyList()
        failed = created?.isFailure == true
        if (session == null) return@LaunchedEffect
        loading = true
        try {
            releases = withTimeout(25_000) {
                withContext(Dispatchers.IO) {
                    session.awaitReady()
                    var trackLookupSucceeded = false
                    val artistUris = trackIds.flatMap { id ->
                        try { session.catalog.track("spotify:track:$id").artists.map { it.uri }.also { trackLookupSucceeded = true } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    }.filter { Regex("spotify:artist:[A-Za-z0-9]{22}").matches(it) }.distinct().take(3)
                    if (!trackLookupSucceeded) error("Recent artists unavailable")
                    val albums = mutableListOf<Album>()
                    var succeeded = false
                    artistUris.forEach { uri ->
                        try { albums += session.catalog.discography(uri, 0, 20).items; succeeded = true }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { }
                    }
                    if (artistUris.isNotEmpty() && !succeeded) error("Artist releases unavailable")
                    guestRecentReleases(albums, LocalDate.now())
                }
            }
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) failed = true else throw e
        } catch (_: Exception) { failed = true }
        finally { loading = false }
    }

    Box(Modifier.fillMaxSize()) {
        if (session != null) key(session) {
            AndroidView(factory = { session.view }, modifier = Modifier.size(1.dp).alpha(0f), onReset = null, onRelease = { session.close() })
        }
        ImmersivePage(
            title = stringResource(R.string.bottom_tab_new),
            onBack = null,
            rootTab = true,
        ) {
            when {
                trackIds.isEmpty() -> item(key = "guest-new:empty") {
                    ImmersiveMessageState(
                        message = stringResource(R.string.guest_new_empty),
                        actionLabel = stringResource(R.string.navigationbar_musicappitems_search_title),
                        onAction = onSearch,
                    )
                }
                loading -> immersiveSongListSkeleton(count = 5, keyPrefix = "guest-new:skeleton")
                failed -> item(key = "guest-new:failed") {
                    ImmersiveMessageState(
                        message = stringResource(R.string.guest_new_failed),
                        actionLabel = stringResource(R.string.catalogue_retry),
                        onAction = { attempt++ },
                    )
                }
                releases.isEmpty() -> item(key = "guest-new:no-releases") {
                    ImmersiveMessageState(
                        message = stringResource(R.string.guest_new_no_releases),
                        actionLabel = stringResource(R.string.navigationbar_musicappitems_search_title),
                        onAction = onSearch,
                    )
                }
                else -> {
                    item(key = "guest-new:features") {
                        BoxWithConstraints(Modifier.padding(bottom = AppSpacing.Section)) {
                            val featureWidth = minOf(maxWidth * 0.82f, 360.dp)
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = Immersive.Gutter),
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.L),
                            ) {
                                itemsIndexed(releases.take(8), key = { i, r -> "feature:${r.entry.uri}:$i" }) { index, release ->
                                    ImmersiveSpotlightCard(
                                        title = release.entry.title,
                                        subtitle = release.entry.subtitle,
                                        imageUrl = release.entry.image,
                                        tone = index,
                                        onClick = { onOpen(release.entry) },
                                        modifier = Modifier.width(featureWidth),
                                    )
                                }
                            }
                        }
                    }
                    item(key = "guest-new:header") {
                        SectionHeader(stringResource(R.string.guest_new_from_listening))
                    }
                    item(key = "guest-new:shelf") {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.L),
                            contentPadding = PaddingValues(horizontal = Immersive.Gutter),
                            modifier = Modifier.fillMaxWidth().padding(bottom = AppSpacing.Section),
                        ) {
                            itemsIndexed(releases, key = { i, r -> "release:${r.entry.uri}:$i" }) { _, release ->
                                val detail = listOf(release.entry.subtitle, release.date)
                                    .filter(String::isNotBlank)
                                    .joinToString(" • ")
                                ImmersiveShelfCard(
                                    title = release.entry.title,
                                    subtitle = detail,
                                    imageUrl = release.entry.image,
                                    onClick = { onOpen(release.entry) },
                                    modifier = Modifier.width(180.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
