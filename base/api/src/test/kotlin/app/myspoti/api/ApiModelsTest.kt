package app.myspoti.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ApiModelsTest {
    @Test fun imageBestPicksSmallestAtLeastMinPxOrLargestFallback() {
        val imgs = listOf(Image("small", 64), Image("med", 300), Image("large", 640))
        assertEquals("med", imgs.best(250)?.url)
        assertEquals("large", imgs.best(1000)?.url)
        assertNull(emptyList<Image>().best(300))
    }

    @Test fun playlistAccessDefaultsToPublic() {
        assertEquals(PlaylistAccess.PUBLIC, PlaylistAccess.of("VIEWER"))
        assertEquals(PlaylistAccess.PRIVATE, PlaylistAccess.of("BLOCKED"))
        assertEquals(PlaylistAccess.COLLABORATIVE, PlaylistAccess.of("CONTRIBUTOR"))
        assertEquals(PlaylistAccess.PUBLIC, PlaylistAccess.of(null))
        assertEquals(PlaylistAccess.PUBLIC, PlaylistAccess.of("UNKNOWN"))
    }

    @Test fun sortedForOrdersTracksAndRespectsDescending() {
        val tracks = listOf(
            Track("spotify:track:1", "Zebra", 200_000, listOf(ArtistRef("a1", "Beta")), AlbumRef("al1", "Moon"), addedAt = "2026-01-02"),
            Track("spotify:track:2", "Alpha", 100_000, listOf(ArtistRef("a2", "Alpha")), AlbumRef("al2", "Sun"), addedAt = "2026-01-01"),
        )
        assertEquals(listOf("Alpha", "Zebra"), tracks.sortedFor(PlaylistSort.TITLE).map { it.name })
        assertEquals(listOf("Zebra", "Alpha"), tracks.sortedFor(PlaylistSort.TITLE, descending = true).map { it.name })
        assertEquals(listOf(100_000L, 200_000L), tracks.sortedFor(PlaylistSort.DURATION).map { it.durationMs })
        assertEquals(listOf("Alpha", "Zebra"), tracks.sortedFor(PlaylistSort.CUSTOM, descending = true).map { it.name })
    }

    @Test fun playerStatePositionAtHandlesPausedSpeedAndNegativeDuration() {
        val playing = PlayerState(
            item = NowPlaying(ItemKind.TRACK, "spotify:track:1", null, "Song", emptyList(), null, null, durationMs = 10_000),
            contextUri = null, isPaused = false, isBuffering = false,
            positionMs = 2_000, timestampMs = 1_000, speed = 1.5,
            shuffle = false, repeat = Repeat.OFF, restrictions = PlayerRestrictions(),
        )
        assertEquals(5_000L, playing.positionAt(3_000))
        assertEquals(10_000L, playing.positionAt(50_000))
        assertEquals(2_000L, playing.copy(isPaused = true).positionAt(50_000))

        // Negative or zero duration must not throw IllegalArgumentException from coerceIn(0, -1).
        val negative = playing.copy(item = playing.item!!.copy(durationMs = -1))
        assertEquals(0L, negative.positionAt(3_000))
    }

    @Test fun mediaKindRecognizesSpotifyUris() {
        assertEquals(MediaKind.TRACK, MediaKind.of("spotify:track:abc"))
        assertEquals(MediaKind.ALBUM, MediaKind.of("spotify:album:abc"))
        assertEquals(MediaKind.ARTIST, MediaKind.of("spotify:artist:abc"))
        assertEquals(MediaKind.PLAYLIST, MediaKind.of("spotify:playlist:abc"))
        assertEquals(MediaKind.COLLECTION, MediaKind.of("spotify:user:alice:collection"))
        assertEquals(MediaKind.USER, MediaKind.of("spotify:user:alice"))
        assertEquals(MediaKind.FOLDER, MediaKind.of("spotify:user:alice:folder:123"))
        assertEquals(MediaKind.UNKNOWN, MediaKind.of("https://example.com"))
    }

    @Test fun friendActivityIsNowPlayingRespectsFlagAndWindow() {
        val user = UserRef("spotify:user:u", "User", null)
        val explicit = FriendActivity(user, null, null, timestampMs = 0L, playing = true)
        assertTrue(explicit.isNowPlaying(nowMs = 999_999_999L))
        val inferred = FriendActivity(user, null, null, timestampMs = 1_000L, playing = null)
        assertTrue(inferred.isNowPlaying(nowMs = 1_000L + 60_000L))
        assertFalse(inferred.isNowPlaying(nowMs = 1_000L + FriendActivity.NOW_PLAYING_MS + 1L))
    }

    @Test fun groupRecentsGroupsChildrenAndMergesAcrossDays() {
        val playlistDay2 = RecentItem("spotify:playlist:p1", MediaKind.PLAYLIST, "Mix", null, emptyList(), playedAtMs = 200L)
        val trackA = RecentItem("spotify:track:a", MediaKind.TRACK, "A", null, emptyList(), playedAtMs = 200L)
        val playlistDay1 = RecentItem("spotify:playlist:p1", MediaKind.PLAYLIST, "Mix", null, emptyList(), playedAtMs = 100L)
        val trackB = RecentItem("spotify:track:b", MediaKind.TRACK, "B", null, emptyList(), playedAtMs = 100L)
        val stray = RecentItem("spotify:track:s", MediaKind.TRACK, "Stray", null, emptyList(), playedAtMs = 100L)

        val sections = groupRecents(listOf(
            RecentEntry(playlistDay2, childrenGroup = "g1", groupCount = 1),
            RecentEntry(trackA, group = "g1"),
            RecentEntry(playlistDay1, childrenGroup = "g2", groupCount = 2),
            RecentEntry(trackA, group = "g2"),
            RecentEntry(trackB, group = "g2"),
            RecentEntry(stray),
        ))
        assertEquals(2, sections.size)
        val mergedMix = sections[0].groups.single()
        assertEquals(3, mergedMix.count)
        assertEquals(listOf("spotify:track:a", "spotify:track:b"), mergedMix.plays.map { it.uri })
        assertEquals(listOf("spotify:track:s"), sections[1].groups.single().plays.map { it.uri })
    }
}
