package com.music.spotui.data.ai

import android.app.Application
import android.net.Uri
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalItem
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TasteDnaLocalAudioTest {

    private fun analysis(bpm: Double): TrackAnalysis = TrackAnalysis(
        duration = 180.0,
        contentStart = 0.0,
        contentEnd = 180.0,
        loudnessDb = -10.0,
        key = 0,
        keyStrength = 0.8,
        bpm = bpm,
        steady = true,
        head = null,
        tail = null,
        beats = doubleArrayOf(0.0, 0.5, 1.0, 1.5),
        barStarts = doubleArrayOf(0.0, 2.0),
        barDb = floatArrayOf(-10f, -9f),
        barLowDb = floatArrayOf(-18f, -16f),
        barHighDb = floatArrayOf(-24f, -22f),
        barCentre = floatArrayOf(0f, 0f),
        barNovelty = floatArrayOf(0.1f, 0.2f),
        phraseOffset = 0,
        stereo = true,
        headDown = Double.NaN,
        tailDown = Double.NaN,
        barVocalRisk = floatArrayOf(0.4f, 0.4f),
    )

    private fun localTrack(id: Long, title: String, uriStr: String = "content://media/external/audio/media/$id") =
        LocalTrack(
            id = id,
            uri = Uri.parse(uriStr),
            title = title,
            artist = "Local Artist",
            album = "FLAC Album",
            durationMs = 180_000L,
            artUri = Uri.EMPTY,
            mediaStoreId = id,
        )

    private fun localListen(
        atMs: Long,
        key: String,
        title: String,
        mediaUri: String = "",
        mediaStoreId: Long? = null,
    ) = ListenHistory.Listen(
        atMs = atMs,
        key = key,
        title = title,
        artist = "Local Artist",
        album = "FLAC Album",
        cover = "",
        playedMs = 180_000L,
        source = ListenHistory.Source.LOCAL,
        artists = listOf("Local Artist"),
        mediaUri = mediaUri,
        mediaStoreId = mediaStoreId,
    )

    @Test
    fun tcBug032A_coldStartResolvesAnalyzedLocalFlacBpmFromCachedFileAnalysisAndReturnsNullWhenAbsent() = runBlocking {
        LocalAudioFeatureIndex.clear()
        TasteDnaEngine.clearSessionCache()
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "bug032-io") }
        val compExec = Executors.newSingleThreadExecutor { r -> Thread(r, "bug032-comp") }
        try {
            val base = Instant.parse("2026-12-10T20:00:00Z").toEpochMilli()
            val flacTrack = localTrack(101L, "Cold Start FLAC")
            val unanalyzedTrack = localTrack(102L, "No Analysis FLAC")
            val flacListen = localListen(
                atMs = base,
                key = "local:ms:101",
                title = "Cold Start FLAC",
                mediaUri = flacTrack.uri.toString(),
                mediaStoreId = 101L,
            )
            val analysisByUri = mapOf(flacTrack.uri to analysis(120.0))
            val mapBuildCount = AtomicInteger(0)

            val key = TasteDnaLoadKey(
                sessionKey = TasteDnaSessionKey(isGuest = true, ownerKey = "guest", sessionGeneration = 1L),
                historyRevision = 1L,
                hasAudioPermission = true,
            )
            val coldProfile = TasteDnaEngine.loadForSession(
                key = key,
                zoneId = ZoneOffset.UTC,
                ioDispatcher = ioExec.asCoroutineDispatcher(),
                computeDispatcher = compExec.asCoroutineDispatcher(),
                historyLoader = { listOf(flacListen) },
                resolutionContextLoader = { _, hasPerm ->
                    mapBuildCount.incrementAndGet()
                    TrackIdentity.ResolutionContext(
                        localTracks = listOf(flacTrack, unanalyzedTrack),
                        hasAudioPermission = hasPerm,
                    )
                },
                resolvedFeatureLookup = { listen, resolved ->
                    LocalAudioFeatureIndex.lookup(
                        trackKey = listen.key,
                        spotifyTrackId = listen.spotifyTrackId,
                        localTrack = resolved,
                        analysisLookup = { uri -> analysisByUri[uri] },
                    )
                },
            )

            assertEquals("Canonical local map must be built once on IO", 1, mapBuildCount.get())
            assertEquals("Cold start must display 120 BPM from cached file analysis", 120, coldProfile.avgBpm)
            assertEquals(1, coldProfile.measuredBpmListens)

            // Absent analysis must return avgBpm = null (never invented 110 BPM)
            val unanalyzedListen = localListen(
                atMs = base + 60_000L,
                key = "local:ms:102",
                title = "No Analysis FLAC",
                mediaUri = unanalyzedTrack.uri.toString(),
                mediaStoreId = 102L,
            )
            val absentProfile = TasteDnaEngine.computeDna(
                listens = listOf(unanalyzedListen),
                zoneId = ZoneOffset.UTC,
                resolutionContext = TrackIdentity.ResolutionContext(
                    localTracks = listOf(unanalyzedTrack),
                    hasAudioPermission = true,
                ),
                resolvedFeatureLookup = { listen, resolved ->
                    LocalAudioFeatureIndex.lookup(
                        trackKey = listen.key,
                        spotifyTrackId = listen.spotifyTrackId,
                        localTrack = resolved,
                        analysisLookup = { null },
                    )
                },
            )
            assertNull("Absent cached analysis must yield null avgBpm", absentProfile.avgBpm)
            assertEquals(0, absentProfile.measuredBpmListens)
        } finally {
            LocalAudioFeatureIndex.clear()
            TasteDnaEngine.clearSessionCache()
            ioExec.shutdownNow()
            compExec.shutdownNow()
        }
    }

    @Test
    fun tcBug032B_playWeightedMeanExcludesUncertainAndUnsupportedValuesAndDropsBpmAfterPermissionRevocation() {
        LocalAudioFeatureIndex.clear()
        try {
            val base = Instant.parse("2026-12-10T21:00:00Z").toEpochMilli()
            val track120 = localTrack(201L, "Track 120")
            val track90 = localTrack(202L, "Track 90")
            val trackUnsupported = localTrack(203L, "Unsupported BPM Track")

            // Two colliding playlist items sharing a legacy hash -> ambiguous ID must be excluded.
            val itemA = LocalItem(key = "occ-a", uri = track120.uri.toString(), title = "Track 120", artist = "Local Artist", album = "", durationMs = 180_000L, artUri = "")
            val collidingHash = TrackIdentity.occurrenceHashOf(itemA.key)
            val collidingTrack = localTrack(collidingHash, "Colliding Track", uriStr = "content://media/external/audio/media/$collidingHash")

            val analysisByUri = mapOf(
                track120.uri to analysis(120.0),
                track90.uri to analysis(90.0),
                trackUnsupported.uri to analysis(Double.NaN), // unsupported BPM must NOT turn into fake 110
                collidingTrack.uri to analysis(200.0),
            )

            // Repeat 120 twice + 90 once + unsupported + ambiguous legacy hash -> play-weighted mean = (120 + 120 + 90) / 3 = 110!
            val listens = listOf(
                localListen(base, "local:ms:201", "Track 120", track120.uri.toString(), 201L),
                localListen(base + 60_000L, "local:ms:201", "Track 120", track120.uri.toString(), 201L),
                localListen(base + 120_000L, "local:ms:202", "Track 90", track90.uri.toString(), 202L),
                localListen(base + 180_000L, "local:ms:203", "Unsupported BPM Track", trackUnsupported.uri.toString(), 203L),
                localListen(base + 240_000L, "local:$collidingHash", "Ambiguous Legacy"),
            )

            val grantedCtx = TrackIdentity.ResolutionContext(
                localTracks = listOf(track120, track90, trackUnsupported, collidingTrack),
                playlistItems = listOf(itemA),
                hasAudioPermission = true,
            )
            val grantedProfile = TasteDnaEngine.computeDna(
                listens = listens,
                zoneId = ZoneOffset.UTC,
                resolutionContext = grantedCtx,
                resolvedFeatureLookup = { listen, resolved ->
                    LocalAudioFeatureIndex.lookup(
                        trackKey = listen.key,
                        spotifyTrackId = listen.spotifyTrackId,
                        localTrack = resolved,
                        analysisLookup = { uri -> analysisByUri[uri] },
                    )
                },
            )
            assertEquals("2x120 + 1x90 must yield play-weighted mean 110 BPM", 110, grantedProfile.avgBpm)
            assertEquals("Only the 3 valid measured listens should count toward coverage", 3, grantedProfile.measuredBpmListens)

            // Verify unsupported TrackAnalysis BPM has measuredBpm == null (never invents 110).
            val unsupportedOnly = TasteDnaEngine.computeDna(
                listens = listOf(localListen(base, "local:ms:203", "Unsupported", trackUnsupported.uri.toString(), 203L)),
                zoneId = ZoneOffset.UTC,
                resolutionContext = grantedCtx,
                resolvedFeatureLookup = { listen, resolved ->
                    LocalAudioFeatureIndex.lookup(
                        trackKey = listen.key,
                        spotifyTrackId = listen.spotifyTrackId,
                        localTrack = resolved,
                        analysisLookup = { uri -> analysisByUri[uri] },
                    )
                },
            )
            assertNull("Unsupported NaN/out-of-range analysis BPM must produce null avgBpm", unsupportedOnly.avgBpm)
            assertEquals(0, unsupportedOnly.measuredBpmListens)

            // Revoke audio permission while LocalAudioFeatureIndex cache is WARM -> must return null (no stale/invented BPM).
            val revokedCtx = TrackIdentity.ResolutionContext(
                localTracks = listOf(track120, track90),
                playlistItems = listOf(itemA),
                hasAudioPermission = false,
            )
            val revokedProfile = TasteDnaEngine.computeDna(
                listens = listens.take(3),
                zoneId = ZoneOffset.UTC,
                resolutionContext = revokedCtx,
                resolvedFeatureLookup = { listen, resolved ->
                    LocalAudioFeatureIndex.lookup(
                        trackKey = listen.key,
                        spotifyTrackId = listen.spotifyTrackId,
                        localTrack = resolved,
                        analysisLookup = { uri -> analysisByUri[uri] },
                    )
                },
            )
            assertNull("Revoking audio permission must hide local content:// BPM with no invented value", revokedProfile.avgBpm)
            assertEquals(0, revokedProfile.measuredBpmListens)
        } finally {
            LocalAudioFeatureIndex.clear()
        }
    }
}
