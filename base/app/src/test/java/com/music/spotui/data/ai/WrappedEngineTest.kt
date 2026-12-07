package com.music.spotui.data.ai

import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class WrappedEngineTest {
    private val zone = ZoneId.of("UTC")

    private fun listen(
        title: String,
        artist: String,
        atMs: Long,
        playedMs: Long = 200_000L,
        album: String = "Album",
        spotifyId: String = "",
    ) = ListenHistory.Listen(
        atMs = atMs,
        key = if (spotifyId.isNotBlank()) "spotify:track:$spotifyId" else "local:$artist:$title",
        title = title,
        artist = artist,
        album = album,
        cover = "https://img/$artist.jpg",
        playedMs = playedMs,
        source = ListenHistory.Source.LOCAL,
        artists = listOf(artist),
        spotifyTrackId = spotifyId,
    )

    @Test fun emptyHistoryProducesCleanZeroReport() {
        val report = WrappedEngine.compute(emptyList(), WrappedPeriod.MONTH, isGuest = true, zone = zone)
        assertEquals(0, report.totalListens)
        assertEquals(0L, report.totalMinutes)
        assertTrue(report.topArtists.isEmpty())
        assertTrue(report.topTracks.isEmpty())
    }

    @Test fun computesNightOwlPersonaStreaksAndListeningClock() {
        val now = ZonedDateTime.of(2026, 12, 4, 23, 50, 0, 0, zone).toInstant().toEpochMilli()
        val listens = listOf(
            listen("Yellow", "Coldplay", ZonedDateTime.of(2026, 12, 1, 23, 0, 0, 0, zone).toInstant().toEpochMilli()),
            listen("Sparks", "Coldplay", ZonedDateTime.of(2026, 12, 2, 23, 10, 0, 0, zone).toInstant().toEpochMilli()),
            listen("Fix You", "Coldplay", ZonedDateTime.of(2026, 12, 3, 23, 20, 0, 0, zone).toInstant().toEpochMilli()),
            listen("Yellow", "Coldplay", ZonedDateTime.of(2026, 12, 4, 23, 30, 0, 0, zone).toInstant().toEpochMilli()),
            listen("Strobe", "Deadmau5", ZonedDateTime.of(2026, 12, 4, 14, 0, 0, 0, zone).toInstant().toEpochMilli()),
        )

        val report = WrappedEngine.compute(listens, WrappedPeriod.WEEK, isGuest = true, nowMs = now, zone = zone)
        assertEquals(5, report.totalListens)
        assertEquals(4, report.activeDays)
        assertEquals(4, report.longestDayStreak)
        assertEquals(23, report.peakHour)
        assertEquals(DayOfWeek.FRIDAY, report.peakDayOfWeek)
        assertEquals(ListeningPersona.NIGHT_OWL, report.persona)
        assertEquals("Coldplay", report.topArtists.first().name)
        assertEquals(80, report.topArtistSharePercent)
        assertEquals("Coldplay", report.longestArtistStreakName)
        assertEquals(3, report.longestArtistStreakCount)
        assertNull(report.aura.medianBpm)
    }

    @Test fun computesAutoMixSoundAuraWhenAnalyzedTracksExist() {
        val now = ZonedDateTime.of(2026, 12, 4, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        val listens = (1..6).map { i ->
            listen("Club $i", "Artist $i", now - i * 3_600_000L * 4)
        }
        val audio = WrappedTrackAudio(bpm = 128.0, key = 0, loudnessDb = -5.5, bassEnergy = 0.85f, vocalDensity = 0.4f)
        val report = WrappedEngine.compute(listens, WrappedPeriod.MONTH, isGuest = false, nowMs = now, zone = zone) { audio }

        assertEquals(6, report.aura.analyzedCount)
        assertEquals(128, report.aura.medianBpm)
        assertEquals("Electric & Kinetic", report.aura.label)
        assertNotNull(report.aura.avgEnergyPercent)
        assertTrue(report.aura.avgEnergyPercent!! >= 65)
    }

    @Test fun periodFilteringExcludesOlderListens() {
        val now = ZonedDateTime.of(2026, 12, 4, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        val recent = listen("New Song", "Band A", now - 2 * 86_400_000L)
        val old = listen("Old Song", "Band B", now - 45 * 86_400_000L)

        val weekReport = WrappedEngine.compute(listOf(recent, old), WrappedPeriod.WEEK, isGuest = false, nowMs = now, zone = zone)
        val allReport = WrappedEngine.compute(listOf(recent, old), WrappedPeriod.ALL_TIME, isGuest = false, nowMs = now, zone = zone)

        assertEquals(1, weekReport.totalListens)
        assertEquals("New Song", weekReport.topTracks.first().name)
        assertEquals(2, allReport.totalListens)
    }

    @Test fun longestDayStreakHandlesGapsCorrectly() {
        val dates = setOf(
            LocalDate.of(2026, 11, 1),
            LocalDate.of(2026, 11, 2),
            LocalDate.of(2026, 11, 5),
            LocalDate.of(2026, 11, 6),
            LocalDate.of(2026, 11, 7),
        )
        assertEquals(3, WrappedEngine.computeLongestDayStreak(dates))
    }
}
