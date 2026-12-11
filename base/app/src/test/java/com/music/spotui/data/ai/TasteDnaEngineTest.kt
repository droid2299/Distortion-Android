package com.music.spotui.data.ai

import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class TasteDnaEngineTest {

    private fun sampleListens(artists: List<String>, hourUtc: Int): List<ListenHistory.Listen> {
        val base = Instant.parse("2026-12-10T${hourUtc.toString().padStart(2, '0')}:15:00Z").toEpochMilli()
        return artists.mapIndexed { idx, artist ->
            ListenHistory.Listen(
                atMs = base + idx * 60_000L,
                key = "k$idx",
                title = "Track $idx",
                artist = artist,
                album = "Album",
                cover = "",
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf(artist),
            )
        }
    }

    @Test
    fun encodeAndDecodeRoundTripPreservesProfile() {
        val profile = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf("Daft Punk", "Daft Punk", "Justice", "Parcels"), hourUtc = 23),
            nickname = "Darryl",
            zoneId = ZoneOffset.UTC,
        )
        val code = TasteDnaEngine.encode(profile)
        assertTrue(code.startsWith(TasteDnaEngine.CODE_PREFIX))
        assertTrue(code.length < 400)

        val decoded = TasteDnaEngine.decode(code)
        assertNotNull(decoded)
        assertEquals("Darryl", decoded!!.nickname)
        assertEquals(profile.archetype, decoded.archetype)
        assertEquals(profile.topArtists.map { it.name }, decoded.topArtists.map { it.name })
        assertEquals(profile.clockQuadrants, decoded.clockQuadrants)
    }

    @Test
    fun identicalProfilesScore100AndDisjointScoreLow() {
        val mine = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf("Daft Punk", "Justice", "Air"), hourUtc = 23),
            nickname = "Me",
            zoneId = ZoneOffset.UTC,
        )
        val sameMatch = TasteDnaEngine.compareDna(mine, mine)
        assertEquals(100, sameMatch.scorePercent)
        assertEquals(MatchHeadline.SOULMATES, sameMatch.headlineKey)
        assertEquals(3, sameMatch.sharedArtists.size)

        val different = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf("Taylor Swift", "Kacey Musgraves", "Noah Kahan"), hourUtc = 8),
            nickname = "Alex",
            zoneId = ZoneOffset.UTC,
        )
        val diffMatch = TasteDnaEngine.compareDna(mine, different)
        assertTrue("Expected low match score for disjoint tastes, got ${diffMatch.scorePercent}", diffMatch.scorePercent < 35)
        assertEquals(0, diffMatch.sharedArtists.size)
        assertEquals(3, diffMatch.discoveriesFromFriend.size)
    }

    @Test
    fun decodeRejectsMalformedOrWrongPrefixCodes() {
        assertNull(TasteDnaEngine.decode(""))
        assertNull(TasteDnaEngine.decode("NOTACODE:12345"))
        assertNull(TasteDnaEngine.decode("DSTDNA1:!!!not-base64!!!"))
    }
}
