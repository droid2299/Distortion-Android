package com.music.spotui.data.ai

import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DailyMixEngineTest {
    private val zone = ZoneId.of("UTC")

    private fun listen(
        title: String,
        artist: String,
        atMs: Long,
        playedMs: Long = 180_000L,
        spotifyId: String = "",
        source: ListenHistory.Source = ListenHistory.Source.SPOTIFY,
    ) = ListenHistory.Listen(
        atMs = atMs,
        key = if (spotifyId.isNotBlank()) "spotify:track:$spotifyId" else "local:$artist:$title",
        title = title,
        artist = artist,
        album = "Album $artist",
        cover = "https://img/$artist.jpg",
        playedMs = playedMs,
        source = source,
        artists = listOf(artist),
        spotifyTrackId = spotifyId,
    )

    @Test fun coldStartWithTooFewTracksReturnsEmptySnapshot() {
        val now = ZonedDateTime.of(2026, 12, 4, 14, 0, 0, 0, zone).toInstant().toEpochMilli()
        val listens = listOf(
            listen("Song A", "Artist 1", now - 3_600_000L),
            listen("Song B", "Artist 2", now - 7_200_000L),
        )
        val snap = DailyMixEngine.generate(listens, isGuest = false, nowMs = now, zone = zone)
        assertNull(snap.daylist)
        assertTrue(snap.dailyMixes.isEmpty())
    }

    @Test fun clustersDistinctCoOccurringSessionsIntoSeparateDailyMixes() {
        val now = ZonedDateTime.of(2026, 12, 4, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
        val listens = mutableListOf<ListenHistory.Listen>()
        // Group A (indie rock): played together across 4 sessions
        for (day in 1..4) {
            val base = now - day * 86_400_000L
            listens += listen("Yellow", "Coldplay", base)
            listens += listen("Fix You", "Coldplay", base + 200_000L)
            listens += listen("Somewhere Only We Know", "Keane", base + 400_000L)
            listens += listen("Everybody's Changing", "Keane", base + 600_000L)
            listens += listen("Creep", "Radiohead", base + 800_000L)
        }
        // Group B (electronic): played together in completely separate sessions (hours later)
        for (day in 1..4) {
            val base = now - day * 86_400_000L + 10 * 3_600_000L
            listens += listen("One More Time", "Daft Punk", base)
            listens += listen("Harder Better", "Daft Punk", base + 200_000L)
            listens += listen("D.A.N.C.E.", "Justice", base + 400_000L)
            listens += listen("Genesis", "Justice", base + 600_000L)
            listens += listen("Strobe", "Deadmau5", base + 800_000L)
        }

        val rockAudio = AudioProfile(bpm = 96.0, key = 0, loudnessDb = -10.0, bassEnergy = 0.45f, brightness = 0.55f, vocalDensity = 0.8f, steady = true)
        val edmAudio = AudioProfile(bpm = 128.0, key = 21, loudnessDb = -6.0, bassEnergy = 0.85f, brightness = 0.78f, vocalDensity = 0.25f, steady = true)

        val snap = DailyMixEngine.generate(
            listens = listens,
            isGuest = false,
            nowMs = now,
            zone = zone,
            featureLookup = { key, _, _ ->
                if (key.contains("Coldplay") || key.contains("Keane") || key.contains("Radiohead")) rockAudio else edmAudio
            },
        )

        assertNotNull(snap.daylist)
        assertTrue("Expected at least 2 Daily Mixes, got ${snap.dailyMixes.size}", snap.dailyMixes.size >= 2)
        // Verify Coldplay and Daft Punk land in distinct Daily Mixes.
        val coldplayMix = snap.dailyMixes.firstOrNull { m -> m.tracks.any { it.artist == "Coldplay" } }
        val daftMix = snap.dailyMixes.firstOrNull { m -> m.tracks.any { it.artist == "Daft Punk" } }
        assertNotNull(coldplayMix)
        assertNotNull(daftMix)
        assertTrue("Rock and electronic sessions should separate into different mixes", coldplayMix!!.id != daftMix!!.id)
    }

    @Test fun daylistAdaptsToTimeOfDayUsingBayesianLift() {
        val morningNow = ZonedDateTime.of(2026, 12, 4, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val lateNightNow = ZonedDateTime.of(2026, 12, 4, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        val listens = mutableListOf<ListenHistory.Listen>()

        for (day in 1..6) {
            val morning = ZonedDateTime.of(2026, 11, 20 + day, 8, 15, 0, 0, zone).toInstant().toEpochMilli()
            listens += listen("Morning Coffee $day", "MorningBand", morning)
            listens += listen("Sunlit Drive", "MorningBand", morning + 200_000L)
            listens += listen("Bright Start", "AcousticDuo", morning + 400_000L)

            val night = ZonedDateTime.of(2026, 11, 20 + day, 23, 15, 0, 0, zone).toInstant().toEpochMilli()
            listens += listen("Midnight Rain $day", "NightSynth", night)
            listens += listen("Nocturne", "NightSynth", night + 200_000L)
            listens += listen("After Hours", "AmbientWave", night + 400_000L)
        }

        val morningSnap = DailyMixEngine.generate(listens, isGuest = true, nowMs = morningNow, zone = zone)
        val nightSnap = DailyMixEngine.generate(listens, isGuest = true, nowMs = lateNightNow, zone = zone)

        assertEquals(DaySlot.MORNING, morningSnap.slot)
        assertEquals(DaySlot.LATE_NIGHT, nightSnap.slot)
        assertTrue(morningSnap.daylist!!.tracks.take(2).any { it.artist == "MorningBand" || it.artist == "AcousticDuo" })
        assertTrue(nightSnap.daylist!!.tracks.take(2).any { it.artist == "NightSynth" || it.artist == "AmbientWave" })
    }

    @Test fun sequencingAvoidsBackToBackSameArtistWhenAlternativesExist() {
        val tracks = listOf(
            DailyMixTrack("k1", "T1", "Coldplay", listOf("Coldplay"), "", "", "", ListenHistory.Source.LOCAL, 5, 10.0),
            DailyMixTrack("k2", "T2", "Coldplay", listOf("Coldplay"), "", "", "", ListenHistory.Source.LOCAL, 4, 9.5),
            DailyMixTrack("k3", "T3", "Keane", listOf("Keane"), "", "", "", ListenHistory.Source.LOCAL, 3, 9.0),
            DailyMixTrack("k4", "T4", "Radiohead", listOf("Radiohead"), "", "", "", ListenHistory.Source.LOCAL, 2, 8.5),
        )
        val ordered = DailyMixEngine.sequenceTracks(tracks, limit = 4)
        for (i in 1 until ordered.size) {
            assertTrue("Adjacent tracks repeated artist ${ordered[i].artist}", ordered[i].artist != ordered[i - 1].artist)
        }
    }

    @Test fun deterministicWithinSameDayAndSlot() {
        val now = ZonedDateTime.of(2026, 12, 4, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        val listens = (1..12).map { i ->
            listen("Track $i", "Artist ${i % 4}", now - i * 3_600_000L * 5)
        }
        val first = DailyMixEngine.generate(listens, isGuest = false, nowMs = now, zone = zone)
        val second = DailyMixEngine.generate(listens, isGuest = false, nowMs = now + 60_000L, zone = zone)
        assertEquals(first.daylist?.tracks?.map { it.key }, second.daylist?.tracks?.map { it.key })
        assertEquals(first.dailyMixes.map { it.tracks.map { t -> t.key } }, second.dailyMixes.map { it.tracks.map { t -> t.key } })
    }

    @Test fun marathonDiverseSessionStaysFastWithBoundedArtistCoOccurrence() {
        val now = ZonedDateTime.of(2026, 12, 4, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        // 300 distinct artists in one continuous session (<30m between plays) would create ~45,000
        // pairs with O(K^2); bounded sliding window keeps this strictly linear and fast.
        val listens = (0 until 300).map { i ->
            listen("Song $i", "Artist $i", now - (300 - i) * 180_000L)
        }
        val startNs = System.nanoTime()
        val snap = DailyMixEngine.generate(listens, isGuest = false, nowMs = now, zone = zone)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertNotNull(snap.daylist)
        assertTrue("Expected marathon session mix generation < 3000ms, took ${elapsedMs}ms", elapsedMs < 3_000L)
    }
}
