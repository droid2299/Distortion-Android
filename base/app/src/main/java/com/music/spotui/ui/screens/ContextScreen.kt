package com.music.spotui.ui.screens

import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.headerTint

import com.music.spotui.ui.theme.AppMuted

import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.ui.res.stringResource

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.animatedRow
import com.music.spotui.ui.components.pressable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Group
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.Graph
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.navigation.artistRoute
import app.myspoti.engine.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.AutoAwesome
import app.myspoti.host.android.MyspotiRuntime

private const val RECS_COUNT = 10

/** Album / playlist page, loaded by Spotify id and laid out like the official app. */
class ContextViewModel(
    private val api: Api = Graph.api,
    private val state: CurrentSongState = Graph.currentSongState,
) : ViewModel() {
    companion object {
        // Last pages shown, process-wide (back / forward / reopen are instant).
        private val recent = object : java.util.LinkedHashMap<String, Response<ContextPageModel>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Response<ContextPageModel>>?) = size > 12
        }.let { java.util.Collections.synchronizedMap(it) }

        /** Signed out: the pages shown belong to the old account. */
        fun clearCache() { recent.clear(); inflight.values.forEach { it.cancel() }; inflight.clear() }

        // Look-ups started by a touch (see pressHint), joined by the page when it opens.
        private val inflight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Unit>>()
        private val prefetchScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

        /** A playlist up to this long is prefetched whole, longer ones by their first page. */
        private const val WHOLE_PLAYLIST_MAX = 200

        /** Pages likely to be opened next (top of the library, home shortcuts), loaded quietly. */
        fun prefetchSoon(pages: List<Pair<String, String>>) {
            prefetchScope.launch {
                kotlinx.coroutines.delay(1_000)
                // One after the other: they must not slow down what is on screen.
                for ((type, id) in pages) {
                    prefetch(type, id)
                    inflight["$type:$id"]?.await()
                }
            }
        }

        /** Start loading a page the user is about to open (first page of tracks). */
        fun prefetch(type: String, id: String) {
            if (id.isBlank() && type != "liked") return
            val key = "$type:$id"
            if (recent[key] is Response.Success || inflight.containsKey(key)) return
            inflight[key] = prefetchScope.async {
                try {
                    val api = Graph.api
                    val flow = when (type) {
                        "album" -> api.getAlbumPage(id)
                        "liked" -> api.getLikedPage()
                        else -> api.getPlaylistPage(id)
                    }
                    // The first page of tracks; a playlist of 200 songs or fewer is waited for whole (as
                    // PagePrefetch does), so it opens complete rather than cut after its first 100.
                    var first: Response<ContextPageModel>? = null
                    val settled = flow.first { r ->
                        if (r is Response.Loading) return@first false
                        if (first == null) first = r
                        r !is Response.Success || type != "playlist" || r.data.complete || r.data.tracks.size > WHOLE_PLAYLIST_MAX
                    }
                    val shown = (settled as? Response.Success)?.takeIf { it.data.complete } ?: first
                    if (shown is Response.Success) {
                        recent[key] = shown
                        // The hearts are known before the page opens.
                        val p = shown.data
                        if (p.type != "liked" && p.type != "liked-artist") SongPlayer.libraryContains(
                            p.tracks.mapNotNull { s -> s.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } } + p.uri)
                        // The header's cover (the big one) is on storage before the page draws it.
                        if (p.coverUri.startsWith("http") && !com.music.spotui.data.DataSaver.metered)
                            runCatching { com.bumptech.glide.Glide.with(Graph.app).downloadOnly().load(p.coverUri).submit() }
                    }
                } catch (t: kotlinx.coroutines.CancellationException) {
                    throw t
                } catch (_: Throwable) {
                } finally {
                    inflight.remove(key)
                }
            }
        }
    }
    private val _page = MutableStateFlow<Response<ContextPageModel>>(Response.Loading())
    val page: StateFlow<Response<ContextPageModel>> = _page
    val savedUris = mutableStateOf<Set<String>>(emptySet())
    val contextSaved = mutableStateOf(false)
    /** The page is a playlist the user may change: only there can a track be removed. */
    val editableContext = mutableStateOf(false)
    /** Who can change this playlist: more than one when it is collaborative (their faces in the header). */
    val members = mutableStateOf<List<app.myspoti.api.PlaylistMember>>(emptyList())
    /** On a collaborative playlist: who added each row (by row id, then by song). */
    val adders = mutableStateOf<Map<String, app.myspoti.api.PlaylistMember>>(emptyMap())
    /** Someone else's collaborative playlist this account was never invited to: it can't add to it. */
    val collabLocked = mutableStateOf(false)
    private var key: String? = null
    private var savedChecked = 0

    private var lastType = ""
    private var lastId = ""

    /** A pull-to-refresh is reading the page again. */
    val refreshing = mutableStateOf(false)

    /** "Recommended songs" under an own playlist; null until asked. */
    val recs = mutableStateOf<List<SongsModel>?>(null)
    /** Suggested already (shown, added or refreshed away): not suggested again on this page. */
    private val recsSeen = LinkedHashSet<String>()
    private var recsJob: kotlinx.coroutines.Job? = null

    /** Asks Spotify for songs that fit [p] (its name when it is empty), [refresh] for new ones. */
    fun loadRecs(p: ContextPageModel, refresh: Boolean = false) {
        if (recsJob?.isActive == true) return
        if (!refresh && recs.value != null) return
        recsJob = viewModelScope.launch(Dispatchers.IO) {
            val inList = p.tracks.mapTo(HashSet()) { it.spotifyTrackId }
            val skip = (inList + recsSeen).map { "spotify:track:$it" }
            val got = runCatching { MyspotiRuntime.api.playlists.recommended(p.uri, limit = RECS_COUNT, skip = skip) }
                .getOrDefault(emptyList()).map(api::songOf)
                .filter { it.spotifyTrackId !in inList && it.spotifyTrackId !in recsSeen }
            got.forEach { recsSeen += it.spotifyTrackId }
            recs.value = got
        }
    }

    /** [song] added to the playlist: it leaves the suggestions at once, and one more is asked for when few remain. */
    fun takeRec(p: ContextPageModel, song: SongsModel) {
        val left = recs.value.orEmpty().filter { it.spotifyTrackId != song.spotifyTrackId }
        recs.value = left
        if (left.size < 3) loadRecs(p, refresh = true)
    }

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        reload()
    }

    /** Set by [reload]: the next load skips the short-lived caches (whole Liked list, playlist songs). */
    private var fresh = false

    /** After an edit (name, cover, description): the page from the server again. */
    fun reload() {
        val k = key ?: return
        recent.remove(k)
        key = null
        fresh = true
        // The likes, the members and who added each song are read again with the new list (a
        // song just added showed no face on a collaborative playlist).
        savedChecked = 0
        load(lastType, lastId)
    }

    private var warmedFor = ""

    fun load(type: String, id: String) {
        lastType = type; lastId = id
        if (key == "$type:$id") return
        key = "$type:$id"
        // A page seen recently is on screen from the first frame (no blank, then pop,
        // in the middle of the slide); the network still refreshes it behind.
        recent[key]?.let { _page.value = it }
        val pending = inflight[key]
        viewModelScope.launch(Dispatchers.IO) {
            // Touched a moment ago: join that look-up instead of sending a second one.
            if (pending != null && _page.value !is Response.Success) {
                runCatching { pending.await() }
                recent[key]?.let { _page.value = it }
            }
            // Fetched ahead (PagePrefetch) or opened before, on storage: shown whole at once.
            var fromDisk = false
            // A list downloaded as a whole opens offline: its kept page, the network refreshing it behind.
            val offlineUri = when (type) { "album", "playlist" -> "spotify:$type:$id"; "liked" -> "spotify:collection:tracks"; else -> null }
            if (_page.value !is Response.Success && offlineUri != null)
                com.music.spotui.data.offline.OfflineCollections.offlinePage(offlineUri)?.let { fromDisk = true; _page.value = Response.Success(it) }
            if (_page.value !is Response.Success && type == "playlist")
                com.music.spotui.data.api.ScreenCache.page(id).read()?.let { fromDisk = true; _page.value = Response.Success(it) }
            val force = fresh.also { fresh = false }
            val flow = when (type) {
                "album" -> api.getAlbumPage(id)
                "liked" -> api.getLikedPage(full = force)
                // id: "<artist id>|<artist name>"
                "liked-artist" -> api.getLikedByArtistPage(id.substringBefore('|'), id.substringAfter('|', ""))
                else -> api.getPlaylistPage(id, force = force)
            }
            // Liked Songs: a like or unlike anywhere puts the list right at once.
            if (type == "liked") {
                fun show(songs: List<SongsModel>) {
                    val current = (_page.value as? Response.Success)?.data ?: return
                    val updated = Response.Success(current.copy(
                        tracks = songs,
                        metaLine = Graph.app.resources.getQuantityString(R.plurals.liked_songs_header_metadata_text, songs.size, songs.size),
                    ))
                    _page.value = updated
                    recent[key!!] = updated
                }
                // An unlike leaves the list on the tap, before Spotify has answered (reported: slow).
                viewModelScope.launch(Dispatchers.IO) {
                    SongPlayer.likedTaps.collect { (id, liked) ->
                        if (liked) return@collect
                        val current = (_page.value as? Response.Success)?.data ?: return@collect
                        if (current.tracks.any { it.spotifyTrackId == id }) show(current.tracks.filterNot { it.spotifyTrackId == id })
                    }
                }
                // Once Spotify took it, the newest songs are read again: at once, then once more
                // in case the first read still had the old list.
                viewModelScope.launch(Dispatchers.IO) {
                    SongPlayer.likedChanges.drop(1).collectLatest {
                        api.mergeLikedHead()?.let(::show)
                        kotlinx.coroutines.delay(2_500)
                        api.mergeLikedHead()?.let(::show)
                    }
                }
            }
            try { flow.collect { r ->
                if (r is Response.Loading && _page.value is Response.Success) return@collect
                // Offline or refused: the page already on screen stays rather than an error.
                if (r is Response.Error && fromDisk && _page.value is Response.Success) return@collect
                // A refresh keeps the full list on screen until the new one is complete: the first
                // page alone would cut a long playlist short and lose the place in it.
                if ((refreshing.value || fromDisk) && r is Response.Success && !r.data.complete &&
                    (_page.value as? Response.Success)?.data?.let { it.uri == r.data.uri && it.tracks.size > r.data.tracks.size } == true) return@collect
                _page.value = r
                if (r is Response.Success) {
                    recent[key!!] = r
                    val p = r.data
                    // Its first songs are made ready, so a tap plays at once (an audio-source extension).
                    if (warmedFor != p.uri) { warmedFor = p.uri; viewModelScope.launch { runCatching { com.music.spotui.extensions.ExtensionAudio.warm(p.tracks) } } }
                    if (type == "playlist" && p.complete) com.music.spotui.data.api.PagePrefetch.refreshed(id, p)
                    // Check saved state on the first page and again once complete.
                    if ((savedChecked == 0 && p.tracks.isNotEmpty()) || (p.complete && savedChecked < 2)) {
                        savedChecked = if (p.complete) 2 else 1
                        refreshSaved(p)
                    }
                }
            } } finally { refreshing.value = false }
        }
    }

    private fun refreshSaved(p: ContextPageModel) = viewModelScope.launch {
        if (p.type == "liked" || p.type == "liked-artist") {
            // Everything here is liked by definition.
            savedUris.value = p.tracks.map { "spotify:track:${it.spotifyTrackId}" }.toSet()
            return@launch
        }
        val uris = p.tracks.mapNotNull { s -> s.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } } + p.uri
        // Apart from what follows: the hearts of a 6000-song list are 120 requests one after the
        // other, and the page's own controls (add songs, members, who added what) waited behind
        // all of them.
        launch {
            val saved = SongPlayer.libraryContains(uris)
            savedUris.value = saved
            contextSaved.value = p.uri in saved
            // Reported: a playlist in the Library with an empty heart, nothing to take it out with,
            // until a pull-to-refresh of the Library. The list catches up by itself.
            if (p.type == "playlist") {
                val listed = withContext(Dispatchers.IO) { com.music.spotui.data.preferences.getCachedLibraryEntries(Graph.app) }
                if (com.music.spotui.data.api.LibraryEdits.listedButNotSaved(p.uri, saved, listed)) {
                    app.myspoti.host.android.Logbook.log("library: ${p.uri} listed but not saved, the list is read again")
                    com.music.spotui.data.api.LibraryEdits.reloadSoon()
                }
            }
        }
        // A11: Spotify refuses an edit to a list the user cannot change, so the entry is only
        // offered where it would work (own and collaborative playlists, as Spotify itself).
        if (p.type == "playlist") editableContext.value = withContext(Dispatchers.IO) {
            runCatching { EditablePlaylists.load().any { it.id == p.uri.substringAfterLast(':') } }.getOrDefault(false)
        }
        if (p.type == "playlist" && !p.isBlend) members.value = withContext(Dispatchers.IO) {
            runCatching { MyspotiRuntime.api.playlists.members(p.uri) }.getOrDefault(emptyList())
        }
        // Collaborative: each song shows who added it (the official app's small face on the row).
        val crew = members.value.associateBy { it.username }
        adders.value = if (crew.size < 2) emptyMap() else withContext(Dispatchers.IO) {
            runCatching {
                val out = HashMap<String, app.myspoti.api.PlaylistMember>()
                MyspotiRuntime.api.playlists.addedBy(p.uri).forEach { r ->
                    val m = crew[r.username] ?: return@forEach
                    if (r.rowUid.isNotBlank()) out["row:" + r.rowUid] = m
                    out.putIfAbsent("song:" + r.trackUri.substringAfterLast(':'), m)
                }
                out
            }.getOrDefault(emptyMap())
        }
        // Collaborative yet not editable here: only an invitation link lets this account add songs.
        // Said on the page instead of leaving the user wondering where the + went.
        collabLocked.value = p.type == "playlist" && !p.isBlend && !editableContext.value && withContext(Dispatchers.IO) {
            runCatching { MyspotiRuntime.api.playlists.access(p.uri) == app.myspoti.api.PlaylistAccess.COLLABORATIVE }.getOrDefault(false)
        }
    }

    /**
     * Owner, from the "Shared with" list: a member becomes a collaborator or a listener, or leaves
     * the playlist ([collaborator] null). The list answers at once; a refusal puts back what Spotify has.
     */
    fun changeMember(p: ContextPageModel, m: app.myspoti.api.PlaylistMember, collaborator: Boolean?, onDone: (Boolean) -> Unit) {
        val before = members.value
        members.value = if (collaborator == null) before.filter { it.username != m.username }
        else before.map { if (it.username == m.username) it.copy(isCollaborator = collaborator) else it }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    if (collaborator == null) MyspotiRuntime.api.playlists.removeMember(p.uri, m.username)
                    else MyspotiRuntime.api.playlists.setMemberCollaborator(p.uri, m.username, collaborator)
                }.isSuccess
            }
            if (!ok) members.value = withContext(Dispatchers.IO) {
                runCatching { MyspotiRuntime.api.playlists.members(p.uri) }.getOrDefault(before)
            }
            onDone(ok)
        }
    }

    fun toggleContextSaved(p: ContextPageModel) {
        val on = !(SongPlayer.library[p.uri] ?: contextSaved.value)
        com.music.spotui.di.Haptics.toggle(on)
        contextSaved.value = on
        SongPlayer.setSaved(p.uri, on)
    }

    /**
     * The track left this page's playlist: its row goes at once, so the list answers the tap
     * without waiting for Spotify (the write reads every page of the playlist first). A
     * failure puts the page back from the server.
     */
    fun dropTrack(song: SongsModel) {
        val k = key ?: return
        val current = (_page.value as? Response.Success)?.data ?: return
        // The row, not the song: the same song twice in a playlist has the same id twice.
        val at = if (song.rowUid.isNotBlank()) current.tracks.indexOfFirst { it.rowUid == song.rowUid }
            else current.tracks.indexOfFirst { it.id == song.id }
        if (at < 0) return
        val updated = Response.Success(current.copy(tracks = current.tracks.toMutableList().apply { removeAt(at) }))
        _page.value = updated
        recent[k] = updated
    }

    // Moves are written one at a time, in the order they were made.
    private val moveWrites = kotlinx.coroutines.sync.Mutex()

    /**
     * A row of this page's playlist moved by hand: the list takes its new order at once, then
     * Spotify is told. A refusal puts the order back as it was and [onDone] gets false. Returns
     * false when the page could not take the move (its rows changed under the drag).
     */
    fun moveRow(move: PlaylistReorder.RowMove, onDone: (Boolean) -> Unit): Boolean {
        val k = key ?: return false
        val current = (_page.value as? Response.Success)?.data ?: return false
        val tracks = PlaylistReorder.applied(current.tracks, move) { it.rowUid } ?: return false
        val updated = Response.Success(current.copy(tracks = tracks))
        _page.value = updated
        recent[k] = updated
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                moveWrites.withLock {
                    runCatching { MyspotiRuntime.api.playlists.moveTracks(current.uri, listOf(move.uid), move.beforeUid) }.isSuccess
                }
            }
            val id = current.uri.substringAfterLast(':')
            if (ok) withContext(Dispatchers.IO) {
                // The songs kept for this playlist (same count, so reused as they were) are read again,
                // and its copies on storage take the new order.
                Api.invalidatePlaylist(id)
                val now = (_page.value as? Response.Success)?.data?.takeIf { it.uri == current.uri } ?: return@withContext
                com.music.spotui.data.api.PagePrefetch.refreshed(id, now)
                com.music.spotui.data.offline.OfflineCollections.sync(now)
            } else if (_page.value === updated) {
                _page.value = Response.Success(current)
                recent[k] = Response.Success(current)
            } else reload()
            onDone(ok)
        }
        return true
    }

    /** A name or description just saved shows in the header at once; the page is read again behind it. */
    fun showDetails(name: String, description: String) {
        val k = key ?: return
        val current = (_page.value as? Response.Success)?.data ?: return
        val updated = Response.Success(current.copy(name = name, description = description))
        _page.value = updated
        recent[k] = updated
    }

    /**
     * Smart shuffle (Spotify keeps its own for Premium): the playlist shuffled, with one of
     * Spotify's recommendations for it after every [SmartShuffle.EVERY] songs.
     */
    fun playSmart(p: ContextPageModel, first: SongsModel?) {
        viewModelScope.launch { SmartShuffle.start(p, first) }
    }

    fun play(p: ContextPageModel, song: SongsModel, sort: TrackOrder = TrackOrder()) {
        // Local files of the playlist (Spotify holds their tags only): one found on this device
        // plays from there, with the other such files of the list; one not found cannot play,
        // the next song that can does.
        with(com.music.spotui.data.local.LocalFileMatch) {
            val sorted by lazy { sort.apply(p.tracks) }
            if (song.isUnmatchedLocal) {
                val after = sorted.drop(sorted.indexOfFirst { it.id == song.id && it.rowUid == song.rowUid } + 1)
                val next = (after + sorted).firstOrNull { !it.isUnmatchedLocal } ?: return
                return play(p, next, sort)
            }
            if (song.isDeviceFile) {
                viewModelScope.launch {
                    val files = com.music.spotui.data.local.LocalMusic.tracks(Graph.app).associateBy { key(it) }
                    val list = sorted.mapNotNull { files[it.url] }
                    val at = list.indexOfFirst { key(it) == song.url }.coerceAtLeast(0)
                    if (list.isNotEmpty()) com.music.spotui.di.LocalPlayer.play(list, at, shuffle = state.shuffle.value, context = p.name, contextUri = p.uri)
                }
                return
            }
        }
        // No connection (the Web Player cannot stream), or the data saver on mobile data:
        // the page's downloaded songs play from the phone. Online, a downloaded song also plays
        // from its file when the whole list is downloaded (it used to stream anyway).
        val app = Graph.app
        val store = com.music.spotui.data.offline.OfflineStore
        val limited = com.music.spotui.data.DataSaver.active || !store.isOnline(app)
        val ids = if (store.isDownloaded(song.spotifyTrackId)) com.music.spotui.data.offline.LocalPlayPlan.localIds(
            sort.apply(p.tracks).map { it.spotifyTrackId }, song.spotifyTrackId, p.complete,
            offline = !store.isOnline(app), dataSaver = com.music.spotui.data.DataSaver.active, isDownloaded = store::isDownloaded,
        ) else null
        if (ids != null) {
            val local = ids.mapNotNull { store.tracks[it] }
            val at = local.indexOfFirst { it.trackId == song.spotifyTrackId }.coerceAtLeast(0)
            if (limited && local.size < p.tracks.size)
                android.widget.Toast.makeText(app, app.getString(R.string.offline_only_downloaded, local.size, p.tracks.size), android.widget.Toast.LENGTH_SHORT).show()
            com.music.spotui.di.LocalPlayer.play(local.map(store::toLocalTrack), at, shuffle = state.shuffle.value, context = p.name, contextUri = p.uri)
            return
        }
        // An extension that gives songs' audio (audio-source): the list plays in the local
        // player from there, like downloads; it has nothing for the picked song, Spotify plays.
        if (!limited && com.music.spotui.extensions.Extensions.hasAudioSource()) {
            val shuffle = state.shuffle.value
            SongPlayer.playThroughExtensions(song.spotifyTrackId, song, p.name, { playOnSpotify(p, song, sort) }) { isLatest, _ ->
                com.music.spotui.extensions.ExtensionAudio.playList(sort.apply(p.tracks), song, p.name, shuffle, p.uri, isLatest)
            }
            return
        }
        playOnSpotify(p, song, sort)
    }

    private fun playOnSpotify(p: ContextPageModel, song: SongsModel, sort: TrackOrder) {
        state.updateQueue(p.tracks)
        // B26: keep the list's own name â€” the player header falls back to it when Spotify's
        // context label comes back blank (it then showed the album's name).
        SongPlayer.registerContextName(p.uri, p.name)
        if (p.type == "liked" || p.type == "liked-artist") SongPlayer.registerLikedSongs(p.tracks.map { it.url })
        // Sorted by the user: Spotify plays the list in that order, not the playlist's. An
        // artist's liked songs are a part of Liked Songs: always given, so only they play.
        val order = if (sort.isCustom && p.type != "liked-artist") null else sort.apply(p.tracks).filter { it.spotifyTrackId.isNotBlank() }.map { "spotify:track:${it.spotifyTrackId}" }
        // Myspoti's shuffle (an option): with shuffle on, every song of the list once, in an order of its own.
        if (com.music.spotui.di.AppShuffle.play(p, song, order)) {
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
            return
        }
        if (order != null) state.updateQueue(sort.apply(p.tracks))
        // The audio-source extensions were asked already (or the phone is offline): Spotify plays.
        SongPlayer.playSong(song.url, contextUri = p.uri, order = order, askExtensions = false)
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
    }
}


/** The people of a collaborative playlist: owner first, then collaborators; a tap opens a profile. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun MembersSheet(
    members: List<app.myspoti.api.PlaylistMember>,
    navController: NavController,
    ownPlaylist: Boolean,
    me: String?,
    canLeave: Boolean,
    /** Owner: [collaborator] true/false changes the member's level, null removes the member. */
    onChange: (app.myspoti.api.PlaylistMember, Boolean?) -> Unit,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    com.music.spotui.ui.components.LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(stringResource(R.string.playlist_members_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 12.dp))
            members.forEach { m ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        onDismiss(); navController.navigate(com.music.spotui.ui.navigation.profileRoute(m.username, m.name))
                    }.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    com.music.spotui.ui.components.ProfileAvatar(m.imageUrl, m.name, 44.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(m.name, color = AppText, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(when {
                            m.isOwner -> R.string.playlist_member_owner
                            m.isCollaborator -> R.string.playlist_member_collab
                            else -> R.string.playlist_member_listener
                        }), color = AppMuted, fontSize = 13.sp)
                    }
                    // As the Web Player's "Shared with": the owner's menu per member, "Leave playlist" on a guest's own row.
                    val ownRow = canLeave && me != null && m.username == me
                    if (!m.isOwner && (ownPlaylist || ownRow)) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            Icon(Icons.Default.MoreVert, contentDescription = null, tint = AppText,
                                modifier = Modifier.size(40.dp).clip(CircleShape).clickable { open = true }.padding(8.dp))
                            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = tone(0xFF282828)) {
                                @Composable fun item(label: Int, action: () -> Unit) = androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(label), color = AppText) },
                                    onClick = { open = false; action() })
                                if (ownPlaylist) {
                                    if (m.isCollaborator) item(R.string.playlist_member_remove_collab) { onChange(m, false) }
                                    else item(R.string.playlist_member_make_collab) { onChange(m, true) }
                                    item(R.string.playlist_member_remove) { onChange(m, null) }
                                } else item(R.string.playlist_leave) { onLeave() }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "Sort by" for the songs of a playlist or Liked Songs; [CUSTOM] is Spotify's own order. */
/** Smart shuffle, per playlist (uri), for this session. */
object SmartShuffle {
    const val EVERY = 3
    val on = androidx.compose.runtime.mutableStateOf<String?>(null)
    /** The recommendations mixed into the playing list. */
    val recommended = androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())

    private val keepScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** [trackId] was mixed in by smart shuffle: it is not in the playlist (yet). */
    fun isRecommendation(trackId: String): Boolean = on.value != null && trackId.isNotBlank() && trackId in recommended.value

    /**
     * The + of a recommendation, as in the official app: the song joins the playlist it was mixed
     * into (Liked Songs: it is liked), and is no longer marked as a recommendation.
     */
    fun keep(context: android.content.Context, song: SongsModel) {
        val list = on.value ?: return
        val id = song.spotifyTrackId
        recommended.value = recommended.value - id
        if (!list.startsWith("spotify:playlist:")) {
            if (SongPlayer.currentTrackId == id) SongPlayer.setLiked(true)
            else keepScope.launch { runCatching { Graph.library.add(listOf("spotify:track:$id")) } }
            android.widget.Toast.makeText(context, context.getString(R.string.snackbar_added_to_liked_songs), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        com.music.spotui.data.api.SpotifySync.addTrackToPlaylist(context, list.substringAfterLast(':'), id) { ok ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!ok) recommended.value = recommended.value + id
                val name = SongPlayer.knownContextName(list)
                android.widget.Toast.makeText(context,
                    if (ok) context.getString(R.string.local_added_to, name.ifBlank { context.getString(R.string.smart_shuffle_title) })
                    else context.getString(R.string.playlist_change_refused),
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Smart shuffle can play [contextUri]: a playlist or Liked Songs. */
    fun canPlay(contextUri: String): Boolean = contextUri.startsWith("spotify:playlist:") || contextUri.contains(":collection")

    /**
     * Smart shuffle (Spotify keeps its own for Premium): the playlist shuffled, with one of
     * Spotify's recommendations for it after every [EVERY] songs.
     */
    suspend fun start(p: ContextPageModel, first: SongsModel?, fromPositionMs: Long? = null) {
        val api = Graph.api
        val state = Graph.currentSongState
        on.value = p.uri
        val inList = p.tracks.map { it.spotifyTrackId }.toSet()
        val recs = withContext(Dispatchers.IO) {
            if (p.type == "liked") {
                // Spotify's playlist extender refuses Liked Songs: the radios of a few liked songs instead.
                p.tracks.shuffled().take(3).flatMap { api.getRecommendations(listOf(it.spotifyTrackId)).take(8) }
            } else runCatching { MyspotiRuntime.api.playlists.recommended(p.uri, limit = 20) }.getOrDefault(emptyList()).map(api::songOf)
                // Spotify's extender gives nothing for some playlists: the radios of a few of its songs.
                .ifEmpty { p.tracks.shuffled().take(3).flatMap { runCatching { api.getRecommendations(listOf(it.spotifyTrackId)).take(8) }.getOrDefault(emptyList()) } }
        }.filter { it.spotifyTrackId !in inList }.distinctBy { it.spotifyTrackId }.shuffled()
        val shuffled = p.tracks.shuffled().let { list -> first?.let { f -> listOf(f) + list.filter { it.spotifyTrackId != f.spotifyTrackId } } ?: list }
        if (shuffled.isEmpty()) return
        val mixed = ArrayList<SongsModel>()
        val more = recs.iterator()
        shuffled.forEachIndexed { i, s ->
            mixed += s
            if ((i + 1) % EVERY == 0 && more.hasNext()) mixed += more.next()
        }
        recommended.value = recs.map { it.spotifyTrackId }.toSet()
        // Spotify's shuffle would mix the given order again.
        SongPlayer.setShuffle(false); state.shuffle.value = false
        state.updateQueue(mixed)
        val startSong = mixed.first()
        // Turned on from the player: the song playing goes on where it is, not from its start.
        val position = fromPositionMs?.takeIf { first != null && it > 0 }
        // The song playing going on where it is stays on Spotify; a new play asks the audio-source extensions first.
        SongPlayer.playSong(startSong.url, contextUri = p.uri, order = mixed.map { "spotify:track:${it.spotifyTrackId}" }, positionMs = position,
            songs = mixed, askExtensions = position == null)
        state.updateSongState(startSong.coverUri, startSong.title, startSong.singer, true, startSong.id, 0, startSong.album)
    }

    /** From the player: loads the playing list, then smart-shuffles it, the current song first. */
    suspend fun startFor(contextUri: String, currentTrackId: String): Boolean {
        val api = Graph.api
        val flow = when {
            contextUri.contains(":collection") -> api.getLikedPage()
            contextUri.startsWith("spotify:playlist:") -> api.getPlaylistPage(contextUri.substringAfterLast(':'))
            else -> return false
        }
        val page = (withContext(Dispatchers.IO) { flow.first { it !is Response.Loading } } as? Response.Success)?.data ?: return false
        // Reported: turning it on from the player skipped the song. A long list's page holds only
        // its first tracks, so the song playing was often not found and a random one started
        // instead; the song playing now always stays first.
        val current = page.tracks.firstOrNull { it.spotifyTrackId == currentTrackId }
            ?: SongPlayer.engineQueue.value.current?.takeIf { it.spotifyTrackId == currentTrackId }
        start(page, current, SongPlayer.getCurrentPosition())
        return true
    }
}

/** Text order for sorting (accents ignored): one collator per thread, none is thread-safe. */
private val textOrder = ThreadLocal.withInitial {
    java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
}

enum class TrackSort(val label: Int) {
    CUSTOM(R.string.your_library_sort_order_custom),
    TITLE(R.string.track_sort_title),
    ARTIST(R.string.track_sort_artist),
    ALBUM(R.string.track_sort_album),
    DURATION(R.string.track_sort_duration),
    ADDED(R.string.track_sort_added);

    internal fun natural(songs: List<SongsModel>): List<SongsModel> {
        // One collator per thread: sorting runs at every sort change, not at every recomposition.
        val text = textOrder.get()
        return when (this) {
            CUSTOM -> songs
            TITLE -> songs.sortedWith { a, b -> text.compare(a.title, b.title) }
            ARTIST -> songs.sortedWith { a, b -> text.compare(a.singer, b.singer).takeIf { it != 0 } ?: text.compare(a.album, b.album) }
            ALBUM -> songs.sortedWith { a, b -> text.compare(a.album, b.album).takeIf { it != 0 } ?: text.compare(a.title, b.title) }
            DURATION -> songs.sortedBy { it.durationMs }
            // Newest first; ISO 8601 dates sort as text.
            ADDED -> songs.sortedByDescending { it.addedAt }
        }
    }
}

/**
 * A sort and its direction. [reversed] flips the sort's natural order (A to Z, shortest
 * first, newest first for date added); for [TrackSort.CUSTOM], the playlist from its end.
 */
data class TrackOrder(val sort: TrackSort = TrackSort.CUSTOM, val reversed: Boolean = false) {
    val isCustom get() = sort == TrackSort.CUSTOM && !reversed

    fun apply(songs: List<SongsModel>): List<SongsModel> = sort.natural(songs).let { if (reversed) it.asReversed() else it }

    companion object {
        private const val PREFS = "track_sort"

        fun load(context: android.content.Context, uri: String): TrackOrder {
            val v = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(uri, null) ?: return TrackOrder()
            val sort = TrackSort.entries.firstOrNull { it.name == v.substringBefore(':') } ?: return TrackOrder()
            return TrackOrder(sort, v.endsWith(":reversed"))
        }

        fun save(context: android.content.Context, uri: String, order: TrackOrder) {
            context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().apply {
                if (order == TrackOrder()) remove(uri) else putString(uri, order.sort.name + if (order.reversed) ":reversed" else "")
            }.apply()
        }
    }
}
