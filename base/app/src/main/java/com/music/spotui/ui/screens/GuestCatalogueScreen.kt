package com.music.spotui.ui.screens

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.myspoti.engine.R
import com.music.spotui.data.catalogue.CatalogueDetails
import com.music.spotui.data.catalogue.CatalogueEntry
import com.music.spotui.data.catalogue.CatalogueKind
import com.music.spotui.data.catalogue.CataloguePage
import com.music.spotui.data.catalogue.CatalogueSectionKind
import com.music.spotui.data.catalogue.PublicCatalogueSession
import com.music.spotui.data.catalogue.details
import com.music.spotui.data.catalogue.moreTracks
import com.music.spotui.data.catalogue.searchPage
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.GuestSavedLibrary
import com.music.spotui.data.local.GuestSearchHistory
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCircleButton
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.components.ImmersiveShelf
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveDetailSkeleton
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.immersive.screens.ARTIST_PHOTO_RATIO
import com.music.spotui.ui.immersive.screens.ActionGap
import com.music.spotui.ui.immersive.screens.ArtistBackdrop
import com.music.spotui.ui.immersive.screens.ArtistCompactSongRow
import com.music.spotui.ui.immersive.screens.ArtistNameHeader
import com.music.spotui.ui.immersive.screens.ArtistPlayCircle
import com.music.spotui.ui.immersive.screens.ArtistTopReleaseCard
import com.music.spotui.ui.immersive.screens.BrowseTile
import com.music.spotui.ui.immersive.screens.BrowseTileRow
import com.music.spotui.ui.immersive.screens.HeaderGutter
import com.music.spotui.ui.immersive.screens.ImmersiveAboutText
import com.music.spotui.ui.immersive.screens.ImmersiveChip
import com.music.spotui.ui.immersive.screens.ImmersiveChipRow
import com.music.spotui.ui.immersive.screens.ImmersiveVoiceSearchButton
import com.music.spotui.ui.immersive.screens.MAX_ARTIST_SONGS
import com.music.spotui.ui.immersive.screens.PLAY_ICON_SCALE
import com.music.spotui.ui.immersive.screens.PlayButton
import com.music.spotui.ui.immersive.screens.SLEEVE_FRACTION
import com.music.spotui.ui.immersive.screens.SLEEVE_MAX_HEIGHT
import com.music.spotui.ui.immersive.screens.SONGS_PER_COLUMN
import com.music.spotui.ui.immersive.screens.SideButton
import com.music.spotui.ui.immersive.screens.SleeveShadow
import com.music.spotui.ui.immersive.screens.SleeveShape
import com.music.spotui.ui.immersive.screens.TRACK_COLUMN_FRACTION
import com.music.spotui.ui.immersive.screens.TrackColumnMaxWidth
import com.music.spotui.ui.immersive.screens.releaseDetail
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.immersive.shell.ImmersiveLargeTitle
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopBarHeight
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.theme.AppSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CataloguePathSaver = listSaver<List<CatalogueEntry>, String>(
    save = { path -> path.flatMap { listOf(it.uri, it.title, it.subtitle, it.image, it.kind.name) } },
    restore = { values ->
        values.chunked(5).mapNotNull { row ->
            if (row.size != 5) null else CatalogueKind.entries.find { it.name == row[4] }
                ?.let { CatalogueEntry(row[0], row[1], row[2], row[3], it) }
        }
    },
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GuestCatalogueScreen(
    onLogin: () -> Unit,
    releases: Boolean = false,
    initialEntry: CatalogueEntry? = null,
    onInitialBack: (() -> Unit)? = null,
    onExtensions: () -> Unit = {},
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    var query by rememberSaveable { mutableStateOf("") }
    val history = remember(context) { GuestSearchHistory(context) }
    var recentQueries by remember { mutableStateOf(history.read()) }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val recognized = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().take(200)
            if (recognized.isNotBlank()) {
                query = recognized
                recentQueries = history.add(recognized)
            }
        }
    }
    var category by rememberSaveable { mutableIntStateOf(if (releases) CatalogueKind.ALBUM.ordinal else 0) }
    var path by rememberSaveable(stateSaver = CataloguePathSaver) { mutableStateOf(listOfNotNull(initialEntry)) }
    val saved by GuestSavedLibrary.store.entries.collectAsState()
    LaunchedEffect(Unit) { GuestSavedLibrary.store.load() }
    var attempt by remember { mutableIntStateOf(0) }
    val kind = CatalogueKind.entries[category.coerceIn(CatalogueKind.entries.indices)]
    val creation = remember(attempt) {
        try { Result.success(PublicCatalogueSession(context)) } catch (error: Exception) { Result.failure(error) }
    }
    val session = creation.getOrNull()
    val searchCache = remember(session) { android.util.LruCache<Pair<String, CatalogueKind>, CataloguePage>(8) }
    val detailCache = remember(session) { android.util.LruCache<String, CatalogueDetails>(6) }
    var page by remember { mutableStateOf<CataloguePage?>(null) }
    var detail by remember { mutableStateOf<CatalogueDetails?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var moreFailed by remember { mutableStateOf(false) }
    var moreJob by remember { mutableStateOf<Job?>(null) }
    var playJob by remember { mutableStateOf<Job?>(null) }
    var playbackFailure by remember { mutableStateOf<Pair<List<CatalogueEntry>, CatalogueEntry>?>(null) }
    var failureReason by remember { mutableStateOf(GuestPlaybackIssue.SOURCE_UNAVAILABLE) }
    var addTrack by remember { mutableStateOf<com.music.spotui.data.local.LocalTrack?>(null) }
    addTrack?.let { track -> AddLocalToPlaylistSheet(track) { addTrack = null } }
    val scope = rememberCoroutineScope()
    val selected = path.lastOrNull()
    val key = query.trim() to kind

    fun playTracks(entries: List<CatalogueEntry>, picked: CatalogueEntry, shuffle: Boolean = false) {
        val songs = guestPlaybackSongs(entries)
        val start = if (shuffle && songs.size > 1) songs.random() else songs.firstOrNull { it.url == picked.uri } ?: return
        val ordered = if (shuffle && songs.size > 1) listOf(start) + (songs - start).shuffled() else songs
        playJob?.cancel()
        playbackFailure = null
        playJob = scope.launch {
            val played = try {
                val metadata = try { withContext(Dispatchers.IO) { session?.catalog?.track(start.url) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                ensureActive()
                val enriched = if (metadata == null) start else start.copy(
                    album = metadata.album?.name.orEmpty(),
                    durationMs = metadata.durationMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
                    explicit = metadata.explicit,
                    albumId = metadata.album?.uri?.substringAfterLast(':').orEmpty(),
                )
                val queue = ordered.map { if (it.url == enriched.url) enriched else it }
                com.music.spotui.extensions.ExtensionAudio.playList(queue, enriched, "", false, isLatest = { isActive })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!played && isActive) {
                failureReason = guestPlaybackIssue(
                    com.music.spotui.extensions.Extensions.hasAudioSource(),
                    com.music.spotui.data.offline.OfflineStore.isOnline(context),
                )
                playbackFailure = entries to picked
                android.widget.Toast.makeText(context, R.string.guest_playback_sign_in, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun toggleSaved(entry: CatalogueEntry) {
        val isSaved = saved.any { it.uri == entry.uri }
        com.music.spotui.di.Haptics.toggle(!isSaved)
        scope.launch {
            val ok = GuestSavedLibrary.store.setSaved(entry, !isSaved)
            if (!ok) android.widget.Toast.makeText(context, R.string.guest_save_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun openEntry(entry: CatalogueEntry) {
        keyboard?.hide()
        path = (path + entry).takeLast(20)
    }

    fun back() {
        if (initialEntry != null && path.size == 1 && onInitialBack != null) onInitialBack()
        else path = path.dropLast(1)
    }
    BackHandler(path.isNotEmpty()) { back() }

    LaunchedEffect(key, path, session) {
        playJob?.cancel()
        playbackFailure = null
        moreJob?.cancel()
        loadingMore = false
        moreFailed = false
        failed = false
        loading = false
        if (session == null) return@LaunchedEffect
        try {
            if (selected == null) {
                detail = null
                page = null
                if (key.first.length < 2) return@LaunchedEffect
                searchCache.get(key)?.let { page = it; return@LaunchedEffect }
                loading = true
                delay(400)
                val result = session.searchPage(kind, key.first)
                ensureActive()
                val unique = result.copy(entries = result.entries.distinctBy { it.uri })
                page = unique
                searchCache.put(key, unique)
            } else {
                detail = null
                detailCache.get(selected.uri)?.let { detail = it; return@LaunchedEffect }
                loading = true
                val result = session.details(selected)
                ensureActive()
                detail = result
                detailCache.put(selected.uri, result)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ensureActive()
            app.myspoti.host.android.Logbook.log("public catalogue read failed: ${error.javaClass.simpleName}")
            failed = true
        } finally {
            if (isActive) loading = false
        }
    }

    fun loadMore() {
        if (session == null || loadingMore) return
        val offset = (if (selected == null) page?.nextOffset else detail?.nextOffset)?.takeIf { it < 500 } ?: return
        val expectedPath = path
        val expectedKey = key
        loadingMore = true
        moreFailed = false
        moreJob = scope.launch {
            try {
                val next = if (selected == null) session.searchPage(kind, expectedKey.first, offset) else session.moreTracks(selected, offset)
                ensureActive()
                if (path != expectedPath || (query.trim() to CatalogueKind.entries[category]) != expectedKey) return@launch
                if (selected == null) {
                    val merged = CataloguePage((page.orEmptyEntries() + next.entries).distinctBy { it.uri }.take(500), next.nextOffset)
                    page = merged
                    searchCache.put(expectedKey, merged)
                } else {
                    val current = detail ?: return@launch
                    val merged = current.copy(
                        sections = current.sections.map { section ->
                            if (section.kind == CatalogueSectionKind.SONGS) section.copy(entries = (section.entries + next.entries).take(500)) else section
                        },
                        nextOffset = next.nextOffset,
                    )
                    detail = merged
                    detailCache.put(selected.uri, merged)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                moreFailed = true
            } finally {
                if (isActive) loadingMore = false
            }
        }
    }

    val playbackFailureCard: (@Composable () -> Unit)? = playbackFailure?.let { (entries, picked) ->
        {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                shape = Immersive.Card,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            when (failureReason) {
                                GuestPlaybackIssue.NO_SOURCE -> R.string.guest_playback_no_source
                                GuestPlaybackIssue.OFFLINE -> R.string.guest_playback_offline
                                GuestPlaybackIssue.SOURCE_UNAVAILABLE -> R.string.guest_playback_source_unavailable
                            },
                        ),
                        style = Immersive.Body,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { playTracks(entries, picked) }) { Text(stringResource(R.string.catalogue_retry)) }
                        TextButton(onClick = onExtensions) { Text(stringResource(R.string.guest_manage_extensions)) }
                        TextButton(onClick = onLogin) { Text(stringResource(R.string.guest_connect)) }
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Immersive.Page)) {
        // Keep the hidden WebView alive across search <-> detail transitions.
        if (session != null) key(session) {
            AndroidView(
                factory = { session.view },
                modifier = Modifier.size(1.dp).alpha(0f),
                onReset = null,
                onRelease = { session.close() },
            )
        }

        if (selected != null) {
            if (selected.kind == CatalogueKind.ARTIST) {
                GuestArtistDetailScreen(
                    selected = selected,
                    detail = detail,
                    loading = loading,
                    failed = failed || session == null,
                    errorMessageRes = if (session == null && creation.exceptionOrNull() is UnsupportedOperationException) {
                        R.string.catalogue_webview_required
                    } else {
                        R.string.page_load_failed
                    },
                    isSaved = saved.any { it.uri == selected.uri },
                    playbackFailureCard = playbackFailureCard,
                    onBack = ::back,
                    onRetry = { attempt++ },
                    onToggleSaved = { toggleSaved(detail?.entry ?: selected) },
                    onLogin = onLogin,
                    onPlayTracks = { entries, picked, shuffle -> playTracks(entries, picked, shuffle) },
                    onOpenEntry = ::openEntry,
                    onAddToPlaylist = { song -> addTrack = com.music.spotui.extensions.ExtensionAudio.localTrack(song) },
                )
            } else {
                GuestContextDetailScreen(
                    selected = selected,
                    detail = detail,
                    loading = loading,
                    failed = failed || session == null,
                    errorMessageRes = if (session == null && creation.exceptionOrNull() is UnsupportedOperationException) {
                        R.string.catalogue_webview_required
                    } else {
                        R.string.page_load_failed
                    },
                    isSaved = saved.any { it.uri == selected.uri },
                    loadingMore = loadingMore,
                    moreFailed = moreFailed,
                    playbackFailureCard = playbackFailureCard,
                    onBack = ::back,
                    onRetry = { attempt++ },
                    onToggleSaved = { toggleSaved(detail?.entry ?: selected) },
                    onLogin = onLogin,
                    onPlayTracks = { entries, picked, shuffle -> playTracks(entries, picked, shuffle) },
                    onOpenEntry = ::openEntry,
                    onAddToPlaylist = { song -> addTrack = com.music.spotui.extensions.ExtensionAudio.localTrack(song) },
                    onLoadMore = ::loadMore,
                )
            }
        } else {
            val pageTitle = stringResource(if (releases) R.string.bottom_tab_new else R.string.navigationbar_musicappitems_search_title)
            val listState = rememberLazyListState()
            val browseCols = com.music.spotui.ui.components.windowSize().columns(2, 220.dp)
            val browseTiles = CatalogueKind.entries.map { entry ->
                BrowseTile(key = entry.name, title = catalogueKindLabel(entry), image = "")
            }
            Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
                    modifier = Modifier.fillMaxSize().immersiveHazeSource(),
                ) {
                    item(key = "guest-search:title", contentType = "page:title") {
                        ImmersiveLargeTitle(pageTitle)
                    }
                    stickyHeader(key = "guest-search:field") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Immersive.Page)
                                .padding(top = AppSpacing.XS, bottom = AppSpacing.S),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter),
                            ) {
                                ImmersiveSearchField(
                                    query = query,
                                    onQueryChange = { query = it.take(200) },
                                    onSubmit = { recentQueries = history.add(query); keyboard?.hide() },
                                    focusRequester = searchFocus,
                                    placeholder = stringResource(R.string.search_header_field_hint),
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                ImmersiveVoiceSearchButton(
                                    onClick = {
                                        try {
                                            voice.launch(
                                                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM),
                                            )
                                        } catch (_: ActivityNotFoundException) {
                                            android.widget.Toast.makeText(context, R.string.guest_voice_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                                        } catch (_: SecurityException) {
                                            android.widget.Toast.makeText(context, R.string.guest_voice_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                )
                            }
                            if (query.isNotBlank()) {
                                ImmersiveChipRow {
                                    CatalogueKind.entries.forEachIndexed { index, entry ->
                                        ImmersiveChip(catalogueKindLabel(entry), selected = category == index) { category = index }
                                    }
                                }
                            }
                        }
                    }

                    if (playbackFailureCard != null) {
                        item(key = "guest-search:playback-failure") { playbackFailureCard() }
                    }

                    when {
                        session == null -> item(key = "guest-search:no-session") {
                            ImmersiveMessageState(
                                message = stringResource(
                                    if (creation.exceptionOrNull() is UnsupportedOperationException) R.string.catalogue_webview_required
                                    else R.string.catalogue_failed,
                                ),
                                actionLabel = stringResource(R.string.catalogue_retry),
                                onAction = { attempt++ },
                            )
                        }
                        loading -> immersiveSongListSkeleton(keyPrefix = "skeleton:guest-search")
                        failed -> item(key = "guest-search:failed") {
                            ImmersiveMessageState(
                                message = stringResource(R.string.catalogue_failed),
                                actionLabel = stringResource(R.string.catalogue_retry),
                                onAction = { attempt++ },
                            )
                        }
                        key.first.length < 2 -> {
                            if (recentQueries.isNotEmpty()) {
                                item(key = "guest-search:recent-header") {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            stringResource(R.string.guest_recent_searches),
                                            style = Immersive.Title,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = { recentQueries = history.clear() }) {
                                            Text(stringResource(R.string.guest_clear_searches), color = Immersive.Accent)
                                        }
                                    }
                                }
                                items(recentQueries, key = { "recent:$it" }) { term ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                query = term
                                                recentQueries = history.add(term)
                                                keyboard?.hide()
                                            }
                                            .padding(horizontal = Immersive.Gutter, vertical = AppSpacing.M),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Rounded.Search, contentDescription = null, tint = Immersive.TextSecondary, modifier = Modifier.size(22.dp))
                                        Spacer(Modifier.width(16.dp))
                                        Text(
                                            text = term,
                                            style = Immersive.Body,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.guest_remove_search, term),
                                            tint = Immersive.TextSecondary,
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .clickable(role = Role.Button) { recentQueries = history.remove(term) }
                                                .padding(6.dp),
                                        )
                                    }
                                }
                            }
                            item(key = "guest-search:browse-header") {
                                SectionHeader(stringResource(R.string.browse_all))
                            }
                            items(browseTiles.chunked(browseCols), key = { row -> "browse:" + row.first().key }) { row ->
                                BrowseTileRow(row = row, columns = browseCols) { tile ->
                                    CatalogueKind.entries.find { it.name == tile.key }?.let { picked ->
                                        category = picked.ordinal
                                        searchFocus.requestFocus()
                                        keyboard?.show()
                                    }
                                }
                            }
                        }
                        page?.entries.isNullOrEmpty() -> item(key = "guest-search:empty") {
                            ImmersiveMessageState(
                                stringResource(R.string.assisted_curation_search_empty_view_no_result_title, query.trim()),
                            )
                        }
                        else -> {
                            val entries = page.orEmptyEntries()
                            itemsIndexed(entries, key = { _, entry -> entry.uri }) { index, entry ->
                                CatalogueRow(entry) {
                                    recentQueries = history.add(query)
                                    keyboard?.hide()
                                    path = listOf(entry)
                                }
                                if (index < entries.lastIndex) GuestRowDivider()
                            }
                            val next = page?.nextOffset
                            if (next != null && next < 500) {
                                item(key = "guest-search:more") {
                                    TextButton(
                                        onClick = ::loadMore,
                                        enabled = !loadingMore,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    ) {
                                        Text(
                                            stringResource(
                                                if (loadingMore) R.string.catalogue_loading
                                                else if (moreFailed) R.string.catalogue_retry
                                                else R.string.catalogue_more,
                                            ),
                                            color = Immersive.Accent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                ImmersiveTopBar(pageTitle, listState)
            }
        }
    }
}

/**
 * Signed-out artist page matching [com.music.spotui.ui.immersive.screens.ImmersiveArtistScreen] 1:1:
 * full-bleed edge-to-edge [ArtistBackdrop] dissolving into [Immersive.Page], collapsing glass
 * [ImmersiveTopBar], centered [ArtistNameHeader] with verified badge & monthly listeners,
 * large [ArtistPlayCircle] flanked by circular side buttons, [ArtistTopReleaseCard],
 * 4-row snap-scrolling [ArtistCompactSongRow] columns, horizontal [ImmersiveShelf] discography
 * & related-artist shelves, and About biography.
 */
@SuppressLint("DefaultLocale")
@Composable
internal fun GuestArtistDetailScreen(
    selected: CatalogueEntry,
    detail: CatalogueDetails?,
    loading: Boolean,
    failed: Boolean,
    errorMessageRes: Int,
    isSaved: Boolean,
    playbackFailureCard: (@Composable () -> Unit)?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onToggleSaved: () -> Unit,
    onLogin: () -> Unit,
    onPlayTracks: (List<CatalogueEntry>, CatalogueEntry, Boolean) -> Unit,
    onOpenEntry: (CatalogueEntry) -> Unit,
    onAddToPlaylist: (SongsModel) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Immersive.Page)) {
        val artHeight = (maxWidth / ARTIST_PHOTO_RATIO).coerceAtMost(maxHeight * 0.6f)
        when {
            loading && detail == null -> {
                val listState = rememberLazyListState()
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = false,
                        contentPadding = PaddingValues(bottom = Immersive.BottomChrome),
                        modifier = Modifier.fillMaxSize().immersiveHazeSource(),
                    ) {
                        item(key = "header") { ArtistNameHeader(name = selected.title, artHeight = artHeight) }
                        immersiveDetailSkeleton(isArtist = true)
                    }
                    ImmersiveTopBar(title = "", collapse = { 0f }, onBack = onBack)
                }
            }
            failed && detail == null -> {
                Box(Modifier.fillMaxSize()) {
                    ImmersiveMessageState(
                        message = stringResource(errorMessageRes),
                        actionLabel = stringResource(R.string.retry_button),
                        onAction = onRetry,
                        modifier = Modifier.padding(top = immersiveTopBarHeight()),
                    )
                    ImmersiveTopBar(title = "", collapse = { 0f }, onBack = onBack)
                }
            }
            else -> {
                val current = detail ?: CatalogueDetails(selected, emptyList())
                val overview = current.artistOverview ?: ArtistOverviewModel(
                    id = current.entry.uri.substringAfterLast(':'),
                    name = current.entry.title,
                    headerImage = current.heroImage,
                    avatarImage = current.entry.image,
                )
                val displayName = overview.name.ifBlank { current.entry.title }
                val imageUrl = overview.headerImage.ifBlank { overview.avatarImage }.ifBlank { current.heroImage }
                val pageColor = Immersive.Page
                val songEntries = current.sections.firstOrNull { it.kind == CatalogueSectionKind.SONGS }?.entries.orEmpty()
                val tracks = overview.topTracks
                val playingNow = Graph.currentSongState.playingState.value
                val currentSongUrl = SongPlayer.nowPlaying.value.uri
                val isPlayingFromArtist = playingNow && songEntries.any { it.uri == currentSongUrl }

                var showAbout by remember(overview.id) { mutableStateOf(false) }
                if (showAbout) {
                    ImmersiveAlertDialog(
                        onDismissRequest = { showAbout = false },
                        title = { Text(stringResource(R.string.creator_biography_section_title), color = Immersive.Text) },
                        text = { Text(overview.biography.orEmpty(), color = Immersive.TextSecondary) },
                        confirmButton = {
                            TextButton(onClick = { showAbout = false }) {
                                Text(stringResource(R.string.bottom_actions_close), color = Immersive.Accent)
                            }
                        },
                    )
                }

                val listState = rememberLazyListState()
                val barPx = with(LocalDensity.current) { immersiveTopBarHeight().toPx() }
                val fadePx = with(LocalDensity.current) { 40.dp.toPx() }
                val collapse = remember(listState, barPx, fadePx) {
                    val fraction: () -> Float = {
                        if (listState.firstVisibleItemIndex > 0) 1f
                        else {
                            val header = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: 0f
                            if (header <= 0f) 0f
                            else ((listState.firstVisibleItemScrollOffset - (header - barPx - fadePx)) / fadePx).coerceIn(0f, 1f)
                        }
                    }
                    fraction
                }

                fun openAlbum(album: AlbumsModel) {
                    val uri = if (album.spotifyId.startsWith("spotify:")) album.spotifyId else "spotify:album:${album.spotifyId}"
                    onOpenEntry(CatalogueEntry(uri, album.name, album.artists.ifBlank { displayName }, album.coverUri, CatalogueKind.ALBUM))
                }

                Box(Modifier.fillMaxSize().background(pageColor)) {
                    ArtistBackdrop(
                        imageUrl = imageUrl,
                        pageColor = pageColor,
                        artHeight = artHeight,
                        listState = listState,
                        modifier = Modifier.matchParentSize(),
                    )
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = Immersive.BottomChrome),
                        modifier = Modifier.fillMaxSize().immersiveHazeSource(),
                    ) {
                        item(key = "header") {
                            ArtistNameHeader(name = displayName, artHeight = artHeight) {
                                if (overview.verified) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.Verified, contentDescription = null, tint = Immersive.Accent, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            stringResource(R.string.verified_artist),
                                            style = Immersive.Subhead.copy(color = Immersive.Text, fontWeight = FontWeight.SemiBold),
                                        )
                                    }
                                }
                                overview.monthlyListeners?.let { listeners ->
                                    val compact = android.icu.text.CompactDecimalFormat
                                        .getInstance(java.util.Locale.getDefault(), android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
                                        .format(listeners)
                                    Text(
                                        text = stringResource(R.string.monthly_listeners_text, compact),
                                        style = Immersive.Subhead,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }

                        item(key = "actions") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Immersive.Gutter + 8.dp)
                                    .padding(top = 14.dp, bottom = 22.dp),
                                horizontalArrangement = Arrangement.spacedBy(
                                    if (overview.biography.isNullOrBlank()) ActionGap else 10.dp,
                                    Alignment.CenterHorizontally,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!overview.biography.isNullOrBlank()) {
                                    ImmersiveCircleButton(
                                        icon = Icons.Rounded.Info,
                                        contentDescription = stringResource(R.string.creator_biography_section_title),
                                        onClick = { showAbout = true },
                                        tint = Immersive.Text,
                                        size = SideButton,
                                    )
                                }
                                ArtistPlayCircle(
                                    playing = isPlayingFromArtist,
                                    onClick = {
                                        when {
                                            isPlayingFromArtist -> SongPlayer.pause()
                                            songEntries.isNotEmpty() -> onPlayTracks(songEntries, songEntries.first(), false)
                                            else -> onLogin()
                                        }
                                    },
                                    size = PlayButton,
                                    iconScale = PLAY_ICON_SCALE,
                                    containerColor = Immersive.Accent,
                                )
                                ImmersiveCircleButton(
                                    icon = if (isSaved) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = stringResource(if (isSaved) R.string.guest_remove_saved else R.string.guest_save),
                                    onClick = onToggleSaved,
                                    tint = if (isSaved) Immersive.Accent else Immersive.Text,
                                    size = SideButton,
                                )
                            }
                        }

                        if (playbackFailureCard != null) {
                            item(key = "artist:playback-failure") { playbackFailureCard() }
                        }

                        // Latest release card matching signed-in ImmersiveArtistScreen.
                        overview.popularReleases.maxByOrNull { it.time }?.let { latest ->
                            item(key = "latest-release") {
                                ArtistTopReleaseCard(
                                    album = latest,
                                    label = stringResource(R.string.latest_release_title),
                                    detail = releaseDetail(latest),
                                    onClick = { openAlbum(latest) },
                                )
                            }
                        }

                        // Popular tracks: paged sideways four at a time, identical to signed-in ImmersiveArtistScreen.
                        if (tracks.isNotEmpty()) {
                            item(key = "top-songs") {
                                SectionHeader(stringResource(R.string.artist_popular_tracks))
                                BoxWithConstraints {
                                    val columnWidth = minOf(maxWidth * TRACK_COLUMN_FRACTION, TrackColumnMaxWidth)
                                    val topSongsState = rememberLazyListState()
                                    LazyRow(
                                        state = topSongsState,
                                        contentPadding = PaddingValues(horizontal = Immersive.Gutter),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        flingBehavior = rememberSnapFlingBehavior(lazyListState = topSongsState),
                                    ) {
                                        items(tracks.take(MAX_ARTIST_SONGS).withIndex().chunked(SONGS_PER_COLUMN)) { column ->
                                            Column(Modifier.width(columnWidth)) {
                                                column.forEach { (index, item) ->
                                                    val entry = songEntries.getOrNull(index)
                                                    val isCurrent = item.song.url == currentSongUrl
                                                    ArtistCompactSongRow(
                                                        song = item.song,
                                                        subtitle = item.playcount?.let { "%,d".format(it) } ?: item.song.singer,
                                                        current = isCurrent,
                                                        playing = isCurrent && playingNow,
                                                        onClick = {
                                                            if (entry != null) onPlayTracks(songEntries, entry, false)
                                                        },
                                                        onMore = { onAddToPlaylist(item.song) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Discography shelves: Albums, Singles & EPs, Popular releases.
                        val releases = overview.popularReleases
                        val albums = releases.filter { it.type.lowercase() == "album" || it.type.lowercase() == "compilation" }
                        val singles = releases.filter { it.type.lowercase() == "single" || it.type.lowercase() == "ep" }
                        val untyped = releases.filter { it.type.lowercase() !in setOf("album", "compilation", "single", "ep") }
                        guestReleaseShelf(R.string.artist_releases_albums, albums, "albums", ::openAlbum)
                        guestReleaseShelf(R.string.artist_releases_singles, singles, "singles", ::openAlbum)
                        guestReleaseShelf(R.string.popular_releases_section_title, untyped, "untyped", ::openAlbum)

                        if (overview.appearsOn.isNotEmpty()) {
                            item(key = "appears-on") {
                                ImmersiveShelf(title = stringResource(R.string.appears_on_section_title)) {
                                    items(overview.appearsOn) { album ->
                                        ImmersiveShelfCard(
                                            title = album.name,
                                            subtitle = album.artists,
                                            imageUrl = album.coverUri,
                                            onClick = { openAlbum(album) },
                                        )
                                    }
                                }
                            }
                        }

                        if (overview.relatedArtists.isNotEmpty()) {
                            item(key = "related") {
                                ImmersiveShelf(title = stringResource(R.string.fans_also_like_section_title)) {
                                    items(overview.relatedArtists) { artist ->
                                        ImmersiveShelfCard(
                                            title = artist.name,
                                            subtitle = stringResource(R.string.artist_subtitle),
                                            imageUrl = artist.coverUri,
                                            round = true,
                                            onClick = {
                                                val uri = if (artist.id.startsWith("spotify:")) artist.id else "spotify:artist:${artist.id}"
                                                onOpenEntry(CatalogueEntry(uri, artist.name, "", artist.coverUri, CatalogueKind.ARTIST))
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (!overview.biography.isNullOrBlank()) {
                            item(key = "about") {
                                SectionHeader(stringResource(R.string.creator_biography_section_title))
                                Column(Modifier.padding(horizontal = Immersive.Gutter)) {
                                    if (overview.avatarImage.isNotBlank()) {
                                        ImmersiveCover(
                                            url = overview.avatarImage,
                                            modifier = Modifier.fillMaxWidth().height(200.dp),
                                            shape = Immersive.Card,
                                        )
                                        Spacer(Modifier.height(12.dp))
                                    }
                                    ImmersiveAboutText(overview.biography.orEmpty())
                                }
                            }
                        }
                    }

                    ImmersiveTopBar(
                        title = displayName,
                        collapse = collapse,
                        onBack = onBack,
                        actions = {
                            if (songEntries.isNotEmpty()) {
                                ImmersiveBarAction(
                                    icon = Icons.Rounded.Shuffle,
                                    contentDescription = stringResource(R.string.immersive_shell_shuffle),
                                    onClick = { onPlayTracks(songEntries, songEntries.first(), true) },
                                )
                            }
                            ImmersiveBarAction(
                                icon = Icons.Rounded.Person,
                                contentDescription = stringResource(R.string.guest_connect),
                                onClick = onLogin,
                            )
                        },
                    )
                }
            }
        }
    }
}

private fun LazyListScope.guestReleaseShelf(
    titleRes: Int,
    releases: List<AlbumsModel>,
    key: String,
    onOpen: (AlbumsModel) -> Unit,
) {
    if (releases.isEmpty()) return
    item(key = "releases:$key") {
        ImmersiveShelf(title = stringResource(titleRes)) {
            items(releases) { album ->
                ImmersiveShelfCard(
                    title = album.name,
                    subtitle = releaseDetail(album),
                    imageUrl = album.coverUri,
                    onClick = { onOpen(album) },
                )
            }
        }
    }
}

/**
 * Signed-out album / playlist / track detail screen matching
 * [com.music.spotui.ui.immersive.screens.ImmersiveContextScreen] 1:1:
 * centered framed sleeve with shadow over `surfaceContainerLow` header wash, centered title &
 * metadata, Shuffle circle + accent Play pill + Save heart circle, and [ImmersiveSongRow] track rows.
 */
@Composable
internal fun GuestContextDetailScreen(
    selected: CatalogueEntry,
    detail: CatalogueDetails?,
    loading: Boolean,
    failed: Boolean,
    errorMessageRes: Int,
    isSaved: Boolean,
    loadingMore: Boolean,
    moreFailed: Boolean,
    playbackFailureCard: (@Composable () -> Unit)?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onToggleSaved: () -> Unit,
    onLogin: () -> Unit,
    onPlayTracks: (List<CatalogueEntry>, CatalogueEntry, Boolean) -> Unit,
    onOpenEntry: (CatalogueEntry) -> Unit,
    onAddToPlaylist: (SongsModel) -> Unit,
    onLoadMore: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Immersive.Page)) {
        val sleeve = minOf(maxWidth * SLEEVE_FRACTION, maxHeight * SLEEVE_MAX_HEIGHT)
        when {
            loading && detail == null -> {
                val listState = rememberLazyListState()
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = false,
                        contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
                        modifier = Modifier.fillMaxSize().immersiveHazeSource(),
                    ) {
                        immersiveDetailSkeleton(isArtist = false)
                    }
                    ImmersiveTopBar(title = "", collapse = { 0f }, onBack = onBack)
                }
            }
            failed && detail == null -> {
                Box(Modifier.fillMaxSize()) {
                    ImmersiveMessageState(
                        message = stringResource(errorMessageRes),
                        actionLabel = stringResource(R.string.retry_button),
                        onAction = onRetry,
                        modifier = Modifier.padding(top = immersiveTopBarHeight()),
                    )
                    ImmersiveTopBar(title = "", collapse = { 0f }, onBack = onBack)
                }
            }
            else -> {
                val current = detail ?: CatalogueDetails(selected, emptyList())
                val isAlbum = current.entry.kind == CatalogueKind.ALBUM
                val isTrack = current.entry.kind == CatalogueKind.TRACK
                val songEntries = if (isTrack) listOf(current.entry)
                else current.sections.firstOrNull { it.kind == CatalogueSectionKind.SONGS }?.entries.orEmpty()
                val playingNow = Graph.currentSongState.playingState.value
                val currentSongUrl = SongPlayer.nowPlaying.value.uri
                val isThisPlaying = playingNow && songEntries.any { it.uri == currentSongUrl }

                val listState = rememberLazyListState()
                val barPx = with(LocalDensity.current) { immersiveTopBarHeight().toPx() }
                val fadePx = with(LocalDensity.current) { 40.dp.toPx() }
                val collapse = remember(listState, barPx, fadePx) {
                    val fraction: () -> Float = {
                        if (listState.firstVisibleItemIndex > 0) 1f
                        else {
                            val header = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: 0f
                            if (header <= 0f) 0f
                            else ((listState.firstVisibleItemScrollOffset - (header - barPx - fadePx)) / fadePx).coerceIn(0f, 1f)
                        }
                    }
                    fraction
                }

                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = Immersive.BottomChrome),
                        modifier = Modifier.fillMaxSize().immersiveHazeSource(),
                    ) {
                        item(key = "header") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Immersive.scheme.surfaceContainerLow)
                                    .padding(top = immersiveTopContentPadding(), bottom = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier.size(sleeve).then(
                                        if (app.myspoti.power.LocalLightweightUi.current) Modifier else Modifier.shadow(SleeveShadow, SleeveShape),
                                    ),
                                ) {
                                    ImmersiveCover(
                                        url = current.heroImage.ifBlank { current.entry.image },
                                        modifier = Modifier.matchParentSize(),
                                        shape = SleeveShape,
                                        placeholderIcon = Icons.Rounded.QueueMusic,
                                    )
                                }
                                Spacer(Modifier.height(20.dp))
                                Text(
                                    text = current.entry.title,
                                    style = Immersive.LargeTitle.copy(fontSize = 28.sp, lineHeight = 34.sp),
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = HeaderGutter),
                                )
                                if (current.description.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = current.description,
                                        style = Immersive.Subhead,
                                        textAlign = TextAlign.Center,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = HeaderGutter),
                                    )
                                }
                                if (current.entry.subtitle.isNotBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = current.entry.subtitle,
                                        style = Immersive.Headline.copy(
                                            fontSize = 19.sp,
                                            lineHeight = 24.sp,
                                            fontWeight = FontWeight.Normal,
                                            color = Immersive.TextSecondary,
                                        ),
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = HeaderGutter),
                                    )
                                }
                                if (current.metaLine.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = current.metaLine,
                                        style = Immersive.Caption.copy(fontWeight = FontWeight.Medium),
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = HeaderGutter),
                                    )
                                }

                                Spacer(Modifier.height(18.dp))
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (songEntries.size > 1) {
                                        ImmersiveCircleButton(
                                            icon = Icons.Rounded.Shuffle,
                                            contentDescription = stringResource(R.string.immersive_shell_shuffle),
                                            onClick = { onPlayTracks(songEntries, songEntries.first(), true) },
                                            tint = Immersive.Text,
                                        )
                                    }
                                    if (songEntries.isNotEmpty()) {
                                        Row(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(Immersive.Accent)
                                                .immersiveClickable(
                                                    onClick = {
                                                        if (isThisPlaying) SongPlayer.pause()
                                                        else onPlayTracks(songEntries, songEntries.first(), false)
                                                    },
                                                )
                                                .height(44.dp)
                                                .padding(horizontal = 20.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                if (isThisPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                                contentDescription = null,
                                                tint = Immersive.scheme.onPrimary,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                stringResource(if (isThisPlaying) R.string.immersive_detail_pause else R.string.immersive_shell_play),
                                                color = Immersive.scheme.onPrimary,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                    ImmersiveCircleButton(
                                        icon = if (isSaved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        contentDescription = stringResource(if (isSaved) R.string.guest_remove_saved else R.string.guest_save),
                                        onClick = onToggleSaved,
                                        tint = if (isSaved) Immersive.Accent else Immersive.Text,
                                    )
                                    if (isTrack) {
                                        guestPlaybackSongs(listOf(current.entry)).firstOrNull()?.let { song ->
                                            ImmersiveCircleButton(
                                                icon = Icons.Rounded.PlaylistAdd,
                                                contentDescription = stringResource(R.string.context_menu_add_to_playlist),
                                                onClick = { onAddToPlaylist(song) },
                                                tint = Immersive.Text,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (playbackFailureCard != null) {
                            item(key = "context:playback-failure") { playbackFailureCard() }
                        }

                        current.sections.filter { it.entries.isNotEmpty() }.forEach { section ->
                            when (section.kind) {
                                CatalogueSectionKind.SONGS -> {
                                    val songs = guestPlaybackSongs(section.entries)
                                    val byUri = songs.associateBy { it.url }
                                    itemsIndexed(section.entries, key = { index, entry -> "song:${entry.uri}:$index" }) { index, entry ->
                                        val song = byUri[entry.uri] ?: SongsModel(
                                            id = index + 1,
                                            title = entry.title,
                                            album = current.entry.title,
                                            singer = entry.subtitle,
                                            coverUri = entry.image,
                                            url = entry.uri,
                                            spotifyTrackId = entry.uri.substringAfterLast(':'),
                                        )
                                        val isCurrent = entry.uri == currentSongUrl
                                        ImmersiveSongRow(
                                            song = song,
                                            playing = isCurrent && playingNow,
                                            current = isCurrent,
                                            trackNumber = if (isAlbum) index + 1 else null,
                                            onClick = { onPlayTracks(section.entries, entry, false) },
                                            onMore = { onAddToPlaylist(song) },
                                        )
                                        if (index < section.entries.lastIndex) GuestRowDivider()
                                    }
                                }
                                CatalogueSectionKind.ALBUMS -> {
                                    item(key = "section-albums") {
                                        ImmersiveShelf(title = catalogueSectionLabel(section.kind)) {
                                            items(section.entries, key = { it.uri }) { entry ->
                                                ImmersiveShelfCard(
                                                    title = entry.title,
                                                    subtitle = entry.subtitle,
                                                    imageUrl = entry.image,
                                                    onClick = { onOpenEntry(entry) },
                                                )
                                            }
                                        }
                                    }
                                }
                                CatalogueSectionKind.ARTISTS, CatalogueSectionKind.RELATED_ARTISTS -> {
                                    item(key = "section-${section.kind}") {
                                        ImmersiveShelf(title = catalogueSectionLabel(section.kind)) {
                                            items(section.entries, key = { it.uri }) { entry ->
                                                ImmersiveShelfCard(
                                                    title = entry.title,
                                                    subtitle = entry.subtitle.ifBlank { stringResource(R.string.artist_subtitle) },
                                                    imageUrl = entry.image,
                                                    round = true,
                                                    onClick = { onOpenEntry(entry) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val next = current.nextOffset
                        if (next != null && next < 500) {
                            item(key = "context:more") {
                                TextButton(
                                    onClick = onLoadMore,
                                    enabled = !loadingMore,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                ) {
                                    Text(
                                        stringResource(
                                            if (loadingMore) R.string.catalogue_loading
                                            else if (moreFailed) R.string.catalogue_retry
                                            else R.string.catalogue_more,
                                        ),
                                        color = Immersive.Accent,
                                    )
                                }
                            }
                        }
                    }

                    ImmersiveTopBar(
                        title = current.entry.title,
                        collapse = collapse,
                        onBack = onBack,
                        actions = {
                            ImmersiveBarAction(
                                icon = Icons.Rounded.Person,
                                contentDescription = stringResource(R.string.guest_connect),
                                onClick = onLogin,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GuestRowDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = ImmersiveRowDividerInset)
            .height(0.5.dp)
            .background(Immersive.Separator),
    )
}

internal enum class GuestPlaybackIssue { NO_SOURCE, OFFLINE, SOURCE_UNAVAILABLE }

/** Do not infer the provider's precise failure from the boolean playback result. */
internal fun guestPlaybackIssue(hasSource: Boolean, online: Boolean): GuestPlaybackIssue = when {
    !hasSource -> GuestPlaybackIssue.NO_SOURCE
    !online -> GuestPlaybackIssue.OFFLINE
    else -> GuestPlaybackIssue.SOURCE_UNAVAILABLE
}

internal fun guestPlaybackSongs(entries: List<CatalogueEntry>): List<SongsModel> {
    val validTrack = Regex("spotify:track:[A-Za-z0-9]{22}")
    return entries.filter { it.kind == CatalogueKind.TRACK && validTrack.matches(it.uri) }.map { entry ->
        SongsModel(
            id = 0,
            title = entry.title,
            album = "",
            singer = entry.subtitle,
            coverUri = entry.image,
            url = entry.uri,
            spotifyTrackId = entry.uri.substringAfterLast(':'),
        )
    }
}

private fun CataloguePage?.orEmptyEntries() = this?.entries.orEmpty()

@Composable
internal fun CatalogueRow(entry: CatalogueEntry, onClick: () -> Unit) {
    ImmersiveListRow(
        title = entry.title,
        subtitle = entry.subtitle.ifBlank { catalogueKindLabel(entry.kind) },
        imageUrl = entry.image,
        round = entry.kind == CatalogueKind.ARTIST,
        onClick = onClick,
    )
}

@Composable
private fun catalogueKindLabel(kind: CatalogueKind): String = stringResource(
    when (kind) {
        CatalogueKind.TRACK -> R.string.catalogue_songs
        CatalogueKind.ALBUM -> R.string.catalogue_albums
        CatalogueKind.ARTIST -> R.string.catalogue_artists
        CatalogueKind.PLAYLIST -> R.string.catalogue_playlists
    },
)

@Composable
private fun catalogueSectionLabel(kind: CatalogueSectionKind): String = stringResource(
    when (kind) {
        CatalogueSectionKind.SONGS -> R.string.catalogue_songs
        CatalogueSectionKind.ALBUMS -> R.string.catalogue_albums
        CatalogueSectionKind.ARTISTS -> R.string.catalogue_artists
        CatalogueSectionKind.RELATED_ARTISTS -> R.string.catalogue_related
    },
)
