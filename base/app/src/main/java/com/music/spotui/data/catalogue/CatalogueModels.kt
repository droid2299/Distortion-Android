package com.music.spotui.data.catalogue

import app.myspoti.api.*
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

enum class CatalogueKind { TRACK, ALBUM, ARTIST, PLAYLIST }
enum class CatalogueSectionKind { SONGS, ALBUMS, ARTISTS, RELATED_ARTISTS }

data class CatalogueEntry(val uri: String, val title: String, val subtitle: String, val image: String, val kind: CatalogueKind)
data class CataloguePage(val entries: List<CatalogueEntry>, val nextOffset: Int?)
data class CatalogueSection(val kind: CatalogueSectionKind, val entries: List<CatalogueEntry>)
data class CatalogueDetails(
    val entry: CatalogueEntry,
    val sections: List<CatalogueSection>,
    val nextOffset: Int? = null,
    val heroImage: String = entry.image,
    val description: String = "",
    val metaLine: String = "",
    val artistOverview: ArtistOverviewModel? = null,
)

private fun List<Image>.artwork() = best(256)?.url.orEmpty()
private fun List<Image>.heroArtwork() = best(640)?.url.orEmpty().ifBlank { artwork() }
internal fun Track.catalogueEntry() = CatalogueEntry(uri, name, artists.joinToString { it.name }, album?.images?.artwork().orEmpty(), CatalogueKind.TRACK)
internal fun Album.catalogueEntry() = CatalogueEntry(uri, name, artists.joinToString { it.name }, images.artwork(), CatalogueKind.ALBUM)
internal fun Artist.catalogueEntry() = CatalogueEntry(uri, name, "", images.artwork(), CatalogueKind.ARTIST)
internal fun Playlist.catalogueEntry() = CatalogueEntry(uri, name, owner.orEmpty(), images.artwork(), CatalogueKind.PLAYLIST)

private fun Track.toSongsModel(index: Int): SongsModel = SongsModel(
    id = uri.hashCode().let { if (it == 0) index + 1 else it },
    title = name,
    album = album?.name.orEmpty(),
    singer = artists.joinToString(", ") { it.name },
    coverUri = album?.images?.artwork().orEmpty(),
    url = uri,
    spotifyTrackId = uri.substringAfterLast(':'),
    explicit = explicit,
    durationMs = durationMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
    albumId = album?.uri?.substringAfterLast(':').orEmpty(),
)

private fun Album.toAlbumsModel(index: Int): AlbumsModel = AlbumsModel(
    id = index,
    artists = artists.joinToString(", ") { it.name },
    coverUri = images.artwork(),
    name = name,
    time = releaseDate.orEmpty(),
    type = type,
    spotifyId = uri.substringAfterLast(':'),
)

private fun Artist.toArtistsModel(): ArtistsModel = ArtistsModel(
    name = name,
    coverUri = images.artwork(),
    id = uri.substringAfterLast(':'),
)

private fun albumMetaLine(album: Album): String {
    val kindLabel = album.type.lowercase().replaceFirstChar { it.uppercase() }
    val year = album.releaseDate?.take(4).orEmpty()
    val count = if (album.trackCount > 0) "${album.trackCount} songs" else ""
    return listOf(kindLabel, year, count).filter { it.isNotBlank() }.joinToString(" • ")
}

private fun playlistMetaLine(playlist: Playlist): String {
    val count = if (playlist.trackCount > 0) "${playlist.trackCount} songs" else ""
    return listOf(count).filter { it.isNotBlank() }.joinToString(" • ")
}

suspend fun PublicCatalogueSession.searchPage(kind: CatalogueKind, query: String, offset: Int = 0): CataloguePage = withContext(Dispatchers.IO) {
    require(query.trim().length in 2..200 && offset in 0..500)
    awaitReady()
    when (kind) {
        CatalogueKind.TRACK -> search.tracks(query.trim(), offset, 20).let { CataloguePage(it.items.map(Track::catalogueEntry), it.nextOffset) }
        CatalogueKind.ALBUM -> search.albums(query.trim(), offset, 20).let { CataloguePage(it.items.map(Album::catalogueEntry), it.nextOffset) }
        CatalogueKind.ARTIST -> search.artists(query.trim(), offset, 20).let { CataloguePage(it.items.map(Artist::catalogueEntry), it.nextOffset) }
        CatalogueKind.PLAYLIST -> search.playlists(query.trim(), offset, 20).let { CataloguePage(it.items.map(Playlist::catalogueEntry), it.nextOffset) }
    }
}

suspend fun PublicCatalogueSession.details(entry: CatalogueEntry): CatalogueDetails = withContext(Dispatchers.IO) {
    awaitReady()
    when (entry.kind) {
        CatalogueKind.TRACK -> {
            val track = catalog.track(entry.uri)
            val album = track.album?.let { CatalogueEntry(it.uri, it.name, "", it.images.artwork(), CatalogueKind.ALBUM) }
            val artists = track.artists.map { CatalogueEntry(it.uri, it.name, "", "", CatalogueKind.ARTIST) }
            CatalogueDetails(
                entry = track.catalogueEntry(),
                sections = listOf(
                    CatalogueSection(CatalogueSectionKind.ALBUMS, listOfNotNull(album)),
                    CatalogueSection(CatalogueSectionKind.ARTISTS, artists),
                ),
                heroImage = track.album?.images?.heroArtwork().orEmpty().ifBlank { entry.image },
                metaLine = track.album?.name.orEmpty(),
            )
        }
        CatalogueKind.ALBUM -> coroutineScope {
            val album = async { catalog.album(entry.uri) }
            val tracks = catalog.albumTracks(entry.uri, 0, 20)
            val loadedAlbum = album.await()
            CatalogueDetails(
                entry = loadedAlbum.catalogueEntry(),
                sections = listOf(CatalogueSection(CatalogueSectionKind.SONGS, tracks.items.map(Track::catalogueEntry))),
                nextOffset = tracks.nextOffset,
                heroImage = loadedAlbum.images.heroArtwork().ifBlank { entry.image },
                metaLine = albumMetaLine(loadedAlbum),
            )
        }
        CatalogueKind.PLAYLIST -> coroutineScope {
            val playlist = async { playlists.playlist(entry.uri) }
            val tracks = playlists.tracks(entry.uri, 0, 20)
            val loadedPlaylist = playlist.await()
            CatalogueDetails(
                entry = loadedPlaylist.catalogueEntry(),
                sections = listOf(CatalogueSection(CatalogueSectionKind.SONGS, tracks.items.map(Track::catalogueEntry))),
                nextOffset = tracks.nextOffset,
                heroImage = loadedPlaylist.images.heroArtwork().ifBlank { entry.image },
                description = loadedPlaylist.description.orEmpty(),
                metaLine = playlistMetaLine(loadedPlaylist),
            )
        }
        CatalogueKind.ARTIST -> {
            val artist = catalog.artistPage(entry.uri)
            val headerImage = artist.headerImages.heroArtwork()
            val avatarImage = artist.artist.images.heroArtwork()
            val overview = ArtistOverviewModel(
                id = artist.artist.uri.substringAfterLast(':'),
                name = artist.artist.name,
                verified = artist.artist.verified,
                monthlyListeners = artist.artist.monthlyListeners,
                biography = artist.biography,
                headerImage = headerImage,
                avatarImage = avatarImage,
                topTracks = artist.topTracks.mapIndexed { i, t -> ArtistTrackUi(t.track.toSongsModel(i), t.playcount) },
                popularReleases = artist.popularReleases.mapIndexed { i, a -> a.toAlbumsModel(i) },
                appearsOn = artist.appearsOn.mapIndexed { i, a -> a.toAlbumsModel(i) },
                relatedArtists = artist.related.map { it.toArtistsModel() },
            )
            CatalogueDetails(
                entry = artist.artist.catalogueEntry(),
                sections = listOf(
                    CatalogueSection(CatalogueSectionKind.SONGS, artist.topTracks.map { it.track.catalogueEntry() }),
                    CatalogueSection(CatalogueSectionKind.ALBUMS, artist.popularReleases.map(Album::catalogueEntry)),
                    CatalogueSection(CatalogueSectionKind.RELATED_ARTISTS, artist.related.map(Artist::catalogueEntry)),
                ),
                heroImage = headerImage.ifBlank { avatarImage }.ifBlank { entry.image },
                artistOverview = overview,
            )
        }
    }
}

suspend fun PublicCatalogueSession.moreTracks(entry: CatalogueEntry, offset: Int): CataloguePage = withContext(Dispatchers.IO) {
    require(offset in 0..500)
    awaitReady()
    val page = when (entry.kind) {
        CatalogueKind.ALBUM -> catalog.albumTracks(entry.uri, offset, 20)
        CatalogueKind.PLAYLIST -> playlists.tracks(entry.uri, offset, 20)
        else -> error("This catalogue item has no track pages")
    }
    CataloguePage(page.items.map(Track::catalogueEntry), page.nextOffset)
}
