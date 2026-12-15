package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.myspoti.engine.R
import com.music.spotui.data.catalogue.CatalogueKind
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.GuestSavedLibrary
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.components.ImmersiveShelf
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.immersive.pages.ImmersiveEqualizerScreen
import com.music.spotui.ui.immersive.pages.ImmersiveLocalFilesScreen
import com.music.spotui.ui.immersive.pages.ImmersivePage
import com.music.spotui.ui.immersive.pages.ImmersiveQueueScreen
import com.music.spotui.ui.immersive.player.ImmersiveMiniPlayer
import com.music.spotui.ui.immersive.player.ImmersivePlayerOverlay
import com.music.spotui.ui.immersive.screens.ImmersiveChip
import com.music.spotui.ui.immersive.screens.ImmersiveChipRow
import com.music.spotui.ui.immersive.shell.DistortionNavigationRail
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.immersive.shell.ImmersiveBottomChrome
import com.music.spotui.ui.immersive.shell.ImmersiveLargeTitle
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.look.LocalReduceMotion
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import kotlinx.coroutines.launch

@Composable
fun GuestScreen(onLogin: () -> Unit) {
    val nav = rememberNavController()
    val widgetRoute by com.music.spotui.widget.WidgetRoutes.pending.collectAsState()
    LaunchedEffect(widgetRoute) {
        val target = widgetRoute ?: return@LaunchedEffect
        com.music.spotui.widget.WidgetRoutes.consume(target)
        PlayerSheet.close()
        runCatching { nav.navigate(target) { launchSingleTop = true } }
    }
    CompositionLocalProvider(
        LocalReduceMotion provides rememberReduceMotion(),
    ) {
        val large = com.music.spotui.ui.components.windowSize().large
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                if (large) DistortionNavigationRail(nav)
                Scaffold(modifier = Modifier.weight(1f)) { _ ->
                    NavHost(
                        navController = nav,
                        startDestination = Routes.Home.route,
                        modifier = Modifier.background(Immersive.Page),
                    ) {
                        composable(Routes.Home.route) {
                            GuestHome(
                                onLogin = onLogin,
                                onLocal = { nav.navigate(Routes.LocalFiles.route) },
                                onRadio = { nav.openGuestTab(Routes.LiveRadio.route) },
                                onBrowse = { nav.openGuestTab(Routes.Search.route) },
                                onPlaylist = { nav.navigate(com.music.spotui.ui.navigation.localPlaylistRoute(it)) },
                                onDailyMix = { nav.navigate(com.music.spotui.ui.navigation.dailyMixRoute(it)) },
                                onWrapped = { nav.navigate(Routes.Wrapped.route) },
                                onTasteDna = { nav.navigate(Routes.TasteDna.route) },
                                onVibeFlow = { nav.navigate(Routes.VibeFlow.route) },
                                onAiDj = { nav.navigate(Routes.AiDj.route) },
                            )
                        }
                        composable("${Routes.DailyMix.route}/{id}") { entry ->
                            val id = entry.arguments?.getString("id").orEmpty()
                            com.music.spotui.ui.immersive.pages.ImmersiveDailyMixScreen(nav, id, isGuest = true)
                        }
                        composable(Routes.Wrapped.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveWrappedScreen(nav, isGuest = true)
                        }
                        composable(Routes.VibeFlow.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveVibeFlowScreen(nav, isGuest = true)
                        }
                        composable(Routes.AiDj.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveAiDjScreen(nav, isGuest = true)
                        }
                        composable(Routes.LocalFiles.route) { ImmersiveLocalFilesScreen(nav, allowPlaylistEdits = true) }
                        composable(Routes.LiveRadio.route) { com.music.spotui.radio.ui.ImmersiveLiveRadioScreen(nav) }
                        composable(Routes.NewReleases.route) {
                            GuestNewScreen(
                                onLogin = onLogin,
                                onSearch = { nav.openGuestTab(Routes.Search.route) },
                                onExtensions = { nav.navigate(Routes.Extensions.route) },
                            )
                        }
                        composable(Routes.Library.route) {
                            GuestLibrary(
                                onLogin = onLogin,
                                onLocal = { nav.navigate(Routes.LocalFiles.route) },
                                onExtensions = { nav.navigate(Routes.Extensions.route) },
                                onPlaylist = { nav.navigate(com.music.spotui.ui.navigation.localPlaylistRoute(it)) },
                                onSaved = { nav.navigate("guest-saved") },
                                onWrapped = { nav.navigate(Routes.Wrapped.route) },
                                onTasteDna = { nav.navigate(Routes.TasteDna.route) },
                                onVibeFlow = { nav.navigate(Routes.VibeFlow.route) },
                                onMoods = { nav.navigate(Routes.Moods.route) },
                                onAiDj = { nav.navigate(Routes.AiDj.route) },
                                onBackup = { nav.navigate(Routes.ListeningBackup.route) },
                                onHygiene = { nav.navigate(Routes.LibraryHygiene.route) },
                                onAnonCounter = { nav.navigate(Routes.AnonymousCounter.route) },
                            )
                        }
                        composable(Routes.Moods.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveMoodsScreen(nav, isGuest = true)
                        }
                        composable(Routes.TasteDna.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveTasteDnaScreen(nav, isGuest = true)
                        }
                        composable(Routes.ListeningBackup.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveBackupScreen(nav, isGuest = true)
                        }
                        composable(Routes.LibraryHygiene.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveHygieneScreen(nav, isGuest = true)
                        }
                        composable(Routes.AnonymousCounter.route) {
                            com.music.spotui.ui.immersive.pages.ImmersiveAnonymousCounterScreen(nav)
                        }
                        composable("guest-saved") {
                            GuestSavedScreen(onBack = { nav.popBackStack() }) { uri ->
                                nav.navigate("guest-saved-item/${android.net.Uri.encode(uri)}")
                            }
                        }
                        composable("guest-saved-item/{uri}") { entry ->
                            val saved by GuestSavedLibrary.store.entries.collectAsState()
                            val uri = entry.arguments?.getString("uri").orEmpty()
                            var selected by remember(uri) { mutableStateOf(saved.firstOrNull { it.uri == uri }) }
                            LaunchedEffect(uri) { GuestSavedLibrary.store.load() }
                            LaunchedEffect(saved, uri) { if (selected == null) selected = saved.firstOrNull { it.uri == uri } }
                            if (selected != null) GuestCatalogueScreen(
                                onLogin = onLogin,
                                initialEntry = selected,
                                onInitialBack = { nav.popBackStack() },
                                onExtensions = { nav.navigate(Routes.Extensions.route) },
                            )
                        }
                        composable("${Routes.LocalPlaylist.route}/{id}") { entry ->
                            entry.arguments?.getString("id")?.let { com.music.spotui.ui.immersive.pages.ImmersiveLocalPlaylistScreen(nav, it) }
                        }
                        composable(Routes.Search.route) {
                            GuestCatalogueScreen(onLogin, onExtensions = { nav.navigate(Routes.Extensions.route) })
                        }
                        composable(Routes.Extensions.route) { com.music.spotui.ui.immersive.pages.ImmersiveExtensionsScreen(nav) }
                        composable("${Routes.Extension.route}/{id}") { com.music.spotui.ui.immersive.pages.ImmersiveExtensionScreen(nav, it.arguments?.getString("id").orEmpty()) }
                        composable("${Routes.ExtensionEntry.route}/{id}") { com.music.spotui.ui.immersive.pages.ImmersiveExtensionEntryScreen(nav, it.arguments?.getString("id").orEmpty()) }
                        composable("extension-page/{id}") { com.music.spotui.ui.screens.ExtensionPageScreen(nav, it.arguments?.getString("id").orEmpty()) }
                        composable(Routes.Queue.route) { ImmersiveQueueScreen(nav) }
                        composable(Routes.Equalizer.route) { ImmersiveEqualizerScreen(nav) }
                    }
                }
            }
            ImmersiveBottomChrome(
                nav,
                miniPlayer = { m -> ImmersiveMiniPlayer(m) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
            ImmersivePlayerOverlay(nav)
        }
    }
}

@Composable
internal fun GuestLibrary(
    onLogin: () -> Unit,
    onLocal: () -> Unit,
    onExtensions: () -> Unit,
    onPlaylist: (String) -> Unit,
    onSaved: () -> Unit = {},
    onWrapped: () -> Unit = {},
    onTasteDna: () -> Unit = {},
    onVibeFlow: () -> Unit = {},
    onMoods: () -> Unit = {},
    onAiDj: () -> Unit = {},
    onBackup: () -> Unit = {},
    onHygiene: () -> Unit = {},
    onAnonCounter: () -> Unit = {},
) {
    var creating by remember { mutableStateOf(false) }
    var searchActive by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        TabReselect.library.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }
    if (creating) NameDialog(
        stringResource(R.string.local_playlist_new),
        "",
        stringResource(R.string.create_playlist_create_button),
        onDismiss = { creating = false },
    ) { name ->
        if (name.isNotBlank()) onPlaylist(com.music.spotui.data.local.LocalPlaylists.create(name).id)
        creating = false
    }
    val playlists = com.music.spotui.data.local.LocalPlaylists.list().filter { it.name.contains(query, ignoreCase = true) }
    val libraryTitle = stringResource(R.string.immersive_library_title)
    val columns = com.music.spotui.ui.components.windowSize().columns(2, 200.dp)
    Box(Modifier.fillMaxSize().background(Immersive.Page)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().immersiveHazeSource(),
            state = listState,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
        ) {
            item(key = "library:header") {
                ImmersiveLargeTitle(libraryTitle)
                if (searchActive) {
                    ImmersiveSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        onSubmit = {},
                        placeholder = stringResource(R.string.library_search_text_hint),
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                    )
                }
                GuestLibraryCategory(Icons.Rounded.QueueMusic, R.string.guest_your_playlists) {
                    scope.launch { listState.animateScrollToItem(1) }
                }
                GuestLibraryCategory(Icons.Rounded.LibraryMusic, R.string.guest_saved_title, onSaved)
                GuestLibraryCategory(Icons.Rounded.AutoAwesome, R.string.wrapped_title, onWrapped)
                GuestLibraryCategory(Icons.Rounded.QrCode2, R.string.taste_dna_title, onTasteDna)
                GuestLibraryCategory(Icons.Rounded.Waves, R.string.vibe_flow_title, onVibeFlow)
                GuestLibraryCategory(Icons.Rounded.AutoAwesome, R.string.moods_title, onMoods)
                GuestLibraryCategory(Icons.Rounded.AutoAwesome, R.string.ai_dj_title, onAiDj)
                GuestLibraryCategory(Icons.Rounded.MusicNote, R.string.local_files_title, onLocal)
                GuestLibraryCategory(Icons.Rounded.Extension, R.string.extensions_title, onExtensions)
                GuestLibraryCategory(Icons.Rounded.Lock, R.string.backup_title, onBackup)
                GuestLibraryCategory(Icons.Rounded.CleaningServices, R.string.hygiene_title, onHygiene)
                GuestLibraryCategory(Icons.Rounded.Insights, R.string.anon_counter_title, onAnonCounter)
            }
            item(key = "library:recent-header") { SectionHeader(stringResource(R.string.library_sort_recently_added)) }
            if (playlists.isEmpty()) {
                item(key = "library:empty") {
                    Text(
                        stringResource(if (query.isBlank()) R.string.guest_library_empty else R.string.catalogue_empty),
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                        style = Immersive.Subhead,
                    )
                }
            } else {
                items(playlists.chunked(columns), key = { it.first().id }) { row ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        row.forEach { playlist ->
                            Column(
                                Modifier
                                    .weight(1f)
                                    .immersiveClickable(onClick = { onPlaylist(playlist.id) }, pressedScale = 0.97f),
                            ) {
                                ImmersiveCover(
                                    playlist.items.firstOrNull()?.artUri,
                                    Modifier.fillMaxWidth().aspectRatio(1f),
                                    shape = Immersive.CoverMedium,
                                )
                                Text(
                                    playlist.name,
                                    style = Immersive.Body.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                                Text(
                                    stringResource(R.string.local_playlist_subtitle),
                                    style = Immersive.Subhead,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            item(key = "library:connect") {
                TextButton(
                    onClick = onLogin,
                    modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 16.dp),
                ) {
                    Text(stringResource(R.string.guest_connect))
                }
            }
        }
        ImmersiveTopBar(libraryTitle, listState) {
            ImmersiveBarAction(Icons.Rounded.Add, stringResource(R.string.create_playlist_content_description), onClick = { creating = true })
            ImmersiveBarAction(Icons.Rounded.Search, stringResource(R.string.library_search_text_hint), onClick = {
                searchActive = !searchActive
                if (!searchActive) query = ""
            })
        }
    }
}

@Composable
private fun GuestLibraryCategory(icon: ImageVector, title: Int, onClick: () -> Unit) {
    Column(Modifier.padding(horizontal = Immersive.Gutter)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = Immersive.Accent, modifier = Modifier.size(22.dp))
            Text(
                stringResource(title),
                modifier = Modifier.weight(1f).padding(start = 14.dp),
                style = Immersive.Body.copy(fontWeight = FontWeight.Medium),
            )
            Icon(Icons.Rounded.ChevronRight, null, tint = Immersive.TextTertiary, modifier = Modifier.size(20.dp))
        }
        HorizontalDivider(Modifier.padding(start = 36.dp), color = Immersive.Separator)
    }
}

@Composable
private fun GuestSavedScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val entries by GuestSavedLibrary.store.entries.collectAsState()
    var loaded by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf<CatalogueKind?>(null) }
    val shown = if (kind == null) entries else entries.filter { it.kind == kind }
    LaunchedEffect(Unit) { GuestSavedLibrary.store.load(); loaded = true }
    ImmersivePage(
        title = stringResource(R.string.guest_saved_title),
        onBack = onBack,
    ) {
        item(key = "saved:chips") {
            ImmersiveChipRow {
                ImmersiveChip(stringResource(R.string.guest_saved_all), selected = kind == null) { kind = null }
                CatalogueKind.entries.forEach { candidate ->
                    val label = when (candidate) {
                        CatalogueKind.TRACK -> R.string.catalogue_songs
                        CatalogueKind.ALBUM -> R.string.catalogue_albums
                        CatalogueKind.ARTIST -> R.string.catalogue_artists
                        CatalogueKind.PLAYLIST -> R.string.catalogue_playlists
                    }
                    ImmersiveChip(stringResource(label), selected = kind == candidate) { kind = candidate }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        when {
            !loaded -> immersiveSongListSkeleton(count = 6, keyPrefix = "saved:skeleton")
            shown.isEmpty() -> item(key = "saved:empty") {
                ImmersiveMessageState(
                    message = stringResource(if (entries.isEmpty()) R.string.guest_saved_empty else R.string.guest_saved_filter_empty),
                )
            }
            else -> itemsIndexed(shown, key = { _, entry -> entry.uri }) { index, entry ->
                CatalogueRow(entry) { onOpen(entry.uri) }
                if (index < shown.lastIndex) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = ImmersiveRowDividerInset)
                            .height(0.5.dp)
                            .background(Immersive.Separator),
                    )
                }
            }
        }
    }
}

internal fun NavHostController.openGuestTab(route: String) {
    val startId = graph.findStartDestination().id
    navigate(route) {
        popUpTo(startId)
        launchSingleTop = true
    }
}

@Composable
internal fun GuestHome(
    onLogin: () -> Unit,
    onLocal: () -> Unit,
    onRadio: () -> Unit,
    onBrowse: () -> Unit = {},
    onPlaylist: (String) -> Unit = {},
    onDailyMix: (String) -> Unit = {},
    onWrapped: () -> Unit = {},
    onTasteDna: () -> Unit = {},
    onVibeFlow: () -> Unit = {},
    onAiDj: () -> Unit = {},
) {
    val recent by GuestListening.recent.collectAsState()
    val dailyMixes = com.music.spotui.data.ai.rememberDailyMixes(isGuest = true)
    val mixTitle = stringResource(R.string.home_your_mix)
    val playlists = com.music.spotui.data.local.LocalPlaylists.list()
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        TabReselect.home.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scheme = MaterialTheme.colorScheme
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(Immersive.Page)
            .immersiveHazeSource(),
        contentPadding = PaddingValues(top = topInset + 12.dp, bottom = Immersive.BottomChrome),
    ) {
        item(key = "guest-home:actions") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.FilledTonalButton(onClick = onWrapped) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.wrapped_short_title))
                }
                androidx.compose.material3.FilledTonalButton(onClick = onVibeFlow) {
                    Icon(Icons.Rounded.Waves, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vibe_flow_title))
                }
                Spacer(Modifier.weight(1f))
                FilledTonalIconButton(onClick = onBrowse) {
                    Icon(Icons.Rounded.Search, stringResource(R.string.navigationbar_musicappitems_search_title))
                }
                FilledTonalIconButton(onClick = onLogin) {
                    Icon(Icons.Rounded.Person, stringResource(R.string.account_page_title))
                }
            }
        }
        item(key = "guest-home:continue") { GuestContinueListening() }
        if (recent.isEmpty()) {
            item(key = "guest-home:welcome") {
                Surface(
                    shape = Immersive.Card,
                    color = scheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Immersive.Gutter, vertical = 14.dp),
                ) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            Icons.Rounded.LibraryMusic,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = scheme.onPrimaryContainer,
                        )
                        Text(
                            stringResource(R.string.guest_title),
                            style = Immersive.LargeTitle.copy(fontSize = 28.sp, lineHeight = 34.sp, color = scheme.onPrimaryContainer),
                        )
                        Text(
                            stringResource(R.string.guest_description),
                            style = Immersive.Body.copy(color = scheme.onPrimaryContainer),
                        )
                    }
                }
            }
        } else {
            item(key = "guest-home:mix") {
                val mixInteraction = remember { MutableInteractionSource() }
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val heroWidth = minOf(maxWidth, 540.dp)
                        val titleSize = (heroWidth.value * 0.175f).coerceIn(38f, 84f)
                        val playSize = (heroWidth * 0.30f).coerceIn(72.dp, 118.dp)
                        Column(Modifier.width(heroWidth).align(Alignment.TopCenter)) {
                            Box(Modifier.fillMaxWidth().height(heroWidth * 0.66f)) {
                                Column(
                                    Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(bottom = 16.dp)
                                        .width(heroWidth - playSize - 8.dp),
                                ) {
                                    Text(
                                        mixTitle,
                                        style = MaterialTheme.typography.displayLarge.copy(
                                            fontSize = titleSize.sp,
                                            lineHeight = (titleSize * 0.94f).sp,
                                            fontWeight = FontWeight.Bold,
                                            textGeometricTransform = TextGeometricTransform(scaleX = 1.08f),
                                        ),
                                        color = scheme.onBackground,
                                    )
                                    Text(
                                        stringResource(R.string.guest_mix_description),
                                        modifier = Modifier.padding(top = 10.dp),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 2,
                                    )
                                }
                                FilledIconButton(
                                    onClick = { LocalPlayer.play(recent, 0, shuffle = true, context = mixTitle) },
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(playSize)
                                        .expressivePress(mixInteraction),
                                    interactionSource = mixInteraction,
                                    shape = CircleShape,
                                ) {
                                    Icon(
                                        Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(R.string.guest_play_mix),
                                        modifier = Modifier.size(playSize * 0.34f),
                                    )
                                }
                            }
                            Box(Modifier.fillMaxWidth().padding(top = 34.dp).aspectRatio(1.48f)) {
                                ImmersiveCover(
                                    recent.first().artUri.toString(),
                                    Modifier.align(Alignment.Center)
                                        .size(heroWidth * 0.48f, heroWidth * 0.70f)
                                        .rotate(39f),
                                    shape = CircleShape,
                                    border = false,
                                )
                                recent.getOrNull(1)?.let { track ->
                                    ImmersiveCover(
                                        track.artUri.toString(),
                                        Modifier.align(Alignment.TopStart).offset(y = 8.dp).size(heroWidth * 0.23f),
                                        shape = CircleShape,
                                        border = false,
                                    )
                                }
                                recent.getOrNull(2)?.let { track ->
                                    ImmersiveCover(
                                        track.artUri.toString(),
                                        Modifier.align(Alignment.BottomEnd).offset(y = (-8).dp).size(heroWidth * 0.23f),
                                        shape = CircleShape,
                                        border = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item(key = "guest-home:recent") {
                ImmersiveShelf(title = stringResource(R.string.guest_recently_played)) {
                    itemsIndexed(recent, key = { _, track -> track.uri.toString() }) { index, track ->
                        ImmersiveShelfCard(
                            title = track.title,
                            subtitle = track.artist,
                            imageUrl = track.artUri.toString(),
                            onClick = { LocalPlayer.play(recent, index, context = mixTitle) },
                        )
                    }
                }
            }
            val artists = recent.filter { it.artist.isNotBlank() }.groupBy { it.artist }
            if (artists.isNotEmpty()) {
                item(key = "guest-home:artists") {
                    ImmersiveShelf(title = stringResource(R.string.guest_artist_mixes)) {
                        items(artists.entries.toList(), key = { it.key }) { (artist, tracks) ->
                            ImmersiveShelfCard(
                                title = artist,
                                subtitle = stringResource(R.string.guest_artist_mix_description),
                                imageUrl = tracks.first().artUri.toString(),
                                round = true,
                                onClick = { LocalPlayer.play(tracks, 0, shuffle = true, context = artist) },
                            )
                        }
                    }
                }
            }
        }
        if (dailyMixes != null && dailyMixes.allMixes.isNotEmpty()) {
            item(key = "guest-home:daily-mixes") {
                com.music.spotui.ui.immersive.pages.DailyMixHomeSection(
                    snapshot = dailyMixes,
                    onOpenMix = onDailyMix,
                )
            }
        }
        if (playlists.isNotEmpty()) {
            item(key = "guest-home:playlists") {
                ImmersiveShelf(title = stringResource(R.string.guest_your_playlists)) {
                    items(playlists, key = { it.id }) { playlist ->
                        ImmersiveShelfCard(
                            title = playlist.name,
                            subtitle = stringResource(R.string.local_playlist_subtitle),
                            imageUrl = playlist.items.firstOrNull()?.artUri,
                            onClick = { onPlaylist(playlist.id) },
                        )
                    }
                }
            }
        }
        item(key = "guest-home:quick-header") {
            SectionHeader(stringResource(R.string.browse_all))
        }
        item(key = "guest-home:ai-dj") {
            GuestCard(Icons.Rounded.AutoAwesome, R.string.ai_dj_title, R.string.ai_dj_card_description, onAiDj)
        }
        item(key = "guest-home:local") {
            GuestCard(Icons.Rounded.MusicNote, R.string.local_files_title, R.string.guest_local_description, onLocal)
        }
        item(key = "guest-home:radio") {
            GuestCard(Icons.Rounded.Podcasts, R.string.bottom_tab_radio, R.string.guest_radio_description, onRadio)
        }
        item(key = "guest-home:browse") {
            GuestCard(Icons.Rounded.Search, R.string.catalogue_title, R.string.catalogue_home_description, onBrowse)
        }
        item(key = "guest-home:connect") {
            Button(
                onClick = onLogin,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 16.dp)
                    .height(50.dp),
            ) {
                Text(stringResource(R.string.guest_connect), style = Immersive.Headline.copy(color = scheme.onPrimary))
            }
        }
    }
}

@Composable
private fun GuestContinueListening() {
    val song = Graph.currentSongState
    val title = song.title.value
    if (title.isBlank()) return
    val playing = song.playingState.value
    Column(Modifier.padding(bottom = 12.dp)) {
        SectionHeader(stringResource(R.string.home_continue_listening))
        Surface(
            onClick = { PlayerSheet.show() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ImmersiveCover(song.coverUri.value, Modifier.size(52.dp), border = false)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.singer.value, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalIconButton(onClick = { if (playing) SongPlayer.pause() else SongPlayer.play() }) {
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (playing) R.string.immersive_player_pause else R.string.immersive_player_play),
                    )
                }
            }
        }
    }
}

@Composable
private fun GuestCard(icon: ImageVector, title: Int, description: Int, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = Immersive.Card,
        color = Immersive.scheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Immersive.scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = Immersive.scheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(title), style = Immersive.Headline)
                Text(stringResource(description), style = Immersive.Subhead)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Immersive.TextTertiary)
        }
    }
}
