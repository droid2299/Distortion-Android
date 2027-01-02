package com.music.spotui.data.local

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.ai.DailyMixEngine
import com.music.spotui.data.ai.GeneratedPlaybackEngine
import com.music.spotui.data.ai.GeneratedTrackItem
import com.music.spotui.data.ai.PromptDjEngine
import com.music.spotui.data.ai.WrappedEngine
import com.music.spotui.data.ai.WrappedPeriod
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.ListenTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Unit and regression tests for BUG-012: Playlist occurrence ID used as media ID.
 *
 * Covers:
 * - TC-BUG-012A: Keeping occurrence UUIDs for intentional playlist repeats, carrying mediaUri and
 *   optional mediaStoreId additively through ListenTracker/ListenHistory/backup, unifying the same
 *   recording once across Wrapped, Daily Mix, AI DJ, and GeneratedPlaybackEngine, and resolving
 *   legacy occurrence hashes when unique playlist proof exists.
 * - TC-BUG-012B: Colliding occurrence IDs (same hash -> two distinct recordings), audio permission
 *   disappearing, and same-title/artist different files never select an unrelated file and retain
 *   unavailable state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrackIdentityTest {
    @Test
    fun identicalIdsOnDifferentVolumesRequireExactRecording() {
        fun track(volume: String) = LocalTrack(
            42L, Uri.parse("content://media/$volume/audio/media/42"),
            "One", "Artist", "", 5000, Uri.EMPTY, mediaStoreId = 42,
        )
        val primary = track("external_primary")
        val card = track("abcd-1234")
        val context = TrackIdentity.ResolutionContext(listOf(primary, card))
        val cardKey = TrackIdentity.canonicalKeyOf(card)
        assertEquals("local:ms:42", TrackIdentity.canonicalKeyOf(primary))
        assertEquals("local:uri:${card.uri}", cardKey)
        assertEquals(card, TrackIdentity.resolveLocalTrack(cardKey, mediaStoreId = 42, ctx = context))
        assertEquals(primary, TrackIdentity.resolveLocalTrack("local:ms:42", primary.uri.toString(), ctx = context))
        assertNull(TrackIdentity.resolveLocalTrack("local:ms:42", ctx = context))
        assertNull(TrackIdentity.resolveLocalTrack("local:42", ctx = context))
        assertNull(TrackIdentity.resolveLocalTrack("local:42", cachedLocalTrack = primary, ctx = context))
        val listen = ListenHistory.Listen(
            atMs = 1000L, key = "local:ms:42", title = "One", artist = "Artist", album = "", cover = "",
            playedMs = 5000L, source = ListenHistory.Source.LOCAL,
        )
        for (id in listOf(null, 42L)) {
            val identity = TrackIdentity.normalizeListen(listen.copy(mediaStoreId = id), context)
            assertEquals("", identity.mediaUri)
            assertNull(TrackIdentity.resolveLocalTrack(
                identity.canonicalKey, identity.mediaUri, identity.mediaStoreId, ctx = context,
            ))
        }
        assertNull(TrackIdentity.resolveLocalTrack(cardKey, ctx = TrackIdentity.ResolutionContext(listOf(primary))))
        assertNull(TrackIdentity.resolveLocalTrack(cardKey, ctx = TrackIdentity.ResolutionContext(listOf(card), hasAudioPermission = false)))
    }


    @Test
    fun changingVolumesFlushesThePriorRecordingEvenWhenIdsMatch() {
        var elapsed = 1000L
        val recorded = mutableListOf<ListenHistory.Listen>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed }, currentTimeMillis = { now + elapsed },
            onRecord = { listen, _ -> recorded += listen },
        )
        val song = SongsModel(42, "Title", "", "Artist", "", "local:42", durationMs = 180000)
        fun report(volume: String, playing: Boolean) {
            tracker.update("local:42", song, ListenHistory.Source.LOCAL, playing, true,
                mediaUri = "content://media/$volume/audio/media/42", mediaStoreId = 42L)
        }
        report("external", true)
        elapsed += 45000
        report("abcd-1234", true)
        elapsed += 45000
        report("abcd-1234", false)
        assertEquals(listOf("local:ms:42", "local:uri:content://media/abcd-1234/audio/media/42"),
            recorded.map { TrackIdentity.canonicalRecordingKey(it) })
    }

    private val zone = ZoneId.of("UTC")
    private val now = ZonedDateTime.of(2026, 12, 10, 20, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun deviceTrack(
        mediaStoreId: Long,
        title: String,
        artist: String = "Local Band",
        album: String = "Local Album",
    ) = LocalTrack(
        id = mediaStoreId,
        uri = Uri.parse("content://media/external/audio/media/$mediaStoreId"),
        title = title,
        artist = artist,
        album = album,
        durationMs = 195_000L,
        artUri = Uri.parse("content://media/external/audio/albumart/$mediaStoreId"),
        mediaStoreId = mediaStoreId,
    )

    // ── TC-BUG-012A: Primary positive identity paths ──

    @Test
    fun tcBug012A_intentionalPlaylistRepeatsKeepDistinctOccurrenceUuidsWhileSharingMediaStoreId() {
        val song = deviceTrack(42L, "Midnight Pulse")
        val first = LocalItem.of(song)
        val second = LocalItem.of(song)

        assertNotEquals("Repeats in a playlist must keep distinct occurrence UUIDs", first.key, second.key)
        val firstTrack = first.toTrack()
        val secondTrack = second.toTrack()
        assertEquals(first.key, firstTrack.occurrenceKey)
        assertEquals(second.key, secondTrack.occurrenceKey)
        assertEquals(42L, firstTrack.mediaStoreId)
        assertEquals(42L, secondTrack.mediaStoreId)
        assertEquals(TrackIdentity.canonicalKeyOf(song), TrackIdentity.canonicalKeyOf(firstTrack))
        assertEquals(TrackIdentity.canonicalKeyOf(song), TrackIdentity.canonicalKeyOf(secondTrack))
    }

    @Test
    fun tcBug012A_listenTrackerAndHistoryCarryMediaUriAndMediaStoreIdAdditively() {
        var elapsed = 1_000L
        val recorded = mutableListOf<ListenHistory.Listen>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { now + elapsed },
            onRecord = { listen, _ -> recorded += listen },
        )

        val mediaTrack = deviceTrack(42L, "Midnight Pulse")
        val playlistItem = LocalItem.of(mediaTrack)
        val occurrenceTrack = playlistItem.toTrack()
        val songModel = SongsModel(
            id = 1,
            title = occurrenceTrack.title,
            album = occurrenceTrack.album,
            singer = occurrenceTrack.artist,
            coverUri = occurrenceTrack.artUri.toString(),
            url = "local:${occurrenceTrack.uri}",
            durationMs = occurrenceTrack.durationMs.toInt(),
        )

        tracker.update(
            nextKey = "local:${occurrenceTrack.id}",
            nextSong = songModel,
            nextSource = ListenHistory.Source.LOCAL,
            isPlaying = true,
            isGuest = true,
            mediaUri = TrackIdentity.mediaUriOf(occurrenceTrack),
            mediaStoreId = TrackIdentity.mediaStoreIdOf(occurrenceTrack),
        )
        elapsed += 45_000L
        tracker.update(
            nextKey = "local:${occurrenceTrack.id}",
            nextSong = songModel,
            nextSource = ListenHistory.Source.LOCAL,
            isPlaying = false,
            isGuest = true,
            mediaUri = TrackIdentity.mediaUriOf(occurrenceTrack),
            mediaStoreId = TrackIdentity.mediaStoreIdOf(occurrenceTrack),
        )

        assertEquals(1, recorded.size)
        val listen = recorded.single()
        assertEquals("local:${occurrenceTrack.id}", listen.key)
        assertEquals("content://media/external/audio/media/42", listen.mediaUri)
        assertEquals(42L, listen.mediaStoreId)

        // JSONL serialize -> parseLine / parseLineStrict roundtrip preserves additive fields.
        val serialized = ListenHistory.serialize(listen)
        assertEquals(listen, ListenHistory.parseLine(serialized))
        assertEquals(listen, ListenHistory.parseLineStrict(serialized))

        // Legacy JSONL lines without mediaUri/mediaStoreId still parse cleanly.
        val legacyJson = """{"at":1700000000000,"key":"local:999","title":"Old Song","artist":"Old Band","album":"Old","cover":"","ms":60000,"src":"LOCAL","artists":["Old Band"],"trackId":""}"""
        val parsedLegacy = ListenHistory.parseLineStrict(legacyJson)
        assertEquals("", parsedLegacy.mediaUri)
        assertNull(parsedLegacy.mediaStoreId)
    }

    @Test
    fun tcBug012A_sameRecordingPlayedViaPlaylistAndLocalFilesUnifiesOnceInWrappedDailyMixAndAiDj() {
        val song42 = deviceTrack(42L, "Midnight Pulse", "Neon Echo")
        val song43 = deviceTrack(43L, "Dawn Runner", "Solar Drift")
        val song44 = deviceTrack(44L, "Velvet Rain", "Cloud Nine")
        val occ1 = LocalItem.of(song42)
        val occ2 = LocalItem.of(song42)

        // Played via playlist occurrence 1 (additive fields), playlist occurrence 2 (legacy hash-only),
        // AND directly via Local Files (MediaStore ID).
        val listens = listOf(
            ListenHistory.Listen(
                atMs = now - 3_600_000L,
                key = "local:${occ1.toTrack().id}",
                title = song42.title,
                artist = song42.artist,
                album = song42.album,
                cover = song42.artUri.toString(),
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf(song42.artist),
                mediaUri = "content://media/external/audio/media/42",
                mediaStoreId = 42L,
            ),
            ListenHistory.Listen(
                atMs = now - 2_400_000L,
                key = "local:${occ2.toTrack().id}",
                title = song42.title,
                artist = song42.artist,
                album = song42.album,
                cover = song42.artUri.toString(),
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf(song42.artist),
                mediaUri = "",
                mediaStoreId = null, // Legacy history line resolved by unique playlist proof
            ),
            ListenHistory.Listen(
                atMs = now - 1_200_000L,
                key = "local:42",
                title = song42.title,
                artist = song42.artist,
                album = song42.album,
                cover = song42.artUri.toString(),
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf(song42.artist),
                mediaUri = "content://media/external_primary/audio/media/42",
                mediaStoreId = 42L,
            ),
            ListenHistory.Listen(
                atMs = now - 900_000L,
                key = "local:43",
                title = song43.title,
                artist = song43.artist,
                album = song43.album,
                cover = song43.artUri.toString(),
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf(song43.artist),
                mediaUri = song43.uri.toString(),
                mediaStoreId = 43L,
            ),
            ListenHistory.Listen(
                atMs = now - 600_000L,
                key = "local:44",
                title = song44.title,
                artist = song44.artist,
                album = song44.album,
                cover = song44.artUri.toString(),
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf(song44.artist),
                mediaUri = song44.uri.toString(),
                mediaStoreId = 44L,
            ),
        )

        val identityCtx = TrackIdentity.ResolutionContext(
            localTracks = listOf(song42, song43, song44),
            playlistItems = listOf(occ1, occ2),
            hasAudioPermission = true,
        )

        // 1. Wrapped: all 3 listens of song42 unify into ONE top track with count = 3.
        val wrapped = WrappedEngine.compute(
            allListens = listens,
            period = WrappedPeriod.WEEK,
            isGuest = true,
            nowMs = now,
            zone = zone,
            identityContext = identityCtx,
        )
        assertEquals(3, wrapped.uniqueTracks)
        val top = wrapped.topTracks.first()
        assertEquals("Midnight Pulse", top.name)
        assertEquals(3, top.count)
        assertEquals("local:ms:42", top.key)
        assertEquals(42L, top.mediaStoreId)
        assertEquals("content://media/external/audio/media/42", top.mediaUri)

        // 2. Daily Mix: song42 appears ONCE in the generated mix and resolves to real MediaStore LocalTrack 42.
        val snap = DailyMixEngine.generate(
            listens = listens,
            isGuest = true,
            nowMs = now,
            zone = zone,
            guestSupplement = listOf(song42, song43, song44),
            identityContext = identityCtx,
        )
        assertNotNull(snap.daylist)
        val daylistMatches = snap.daylist!!.tracks.filter { it.title == "Midnight Pulse" }
        assertEquals("Same recording must resolve once in Daily Mix", 1, daylistMatches.size)
        assertEquals(3, daylistMatches.single().playCount)
        assertEquals(song42, daylistMatches.single().localTrack)

        // 3. AI DJ: listens + localFiles unify into ONE candidate with playCount = 3 and resolved LocalTrack.
        val djCandidates = PromptDjEngine.buildCandidates(
            listens = listens,
            isGuest = true,
            localFiles = listOf(song42, song43, song44),
            playlistItems = listOf(occ1, occ2),
            hasAudioPermission = true,
            zone = zone,
        )
        val djMatches = djCandidates.filter { it.title == "Midnight Pulse" }
        assertEquals("Same recording must resolve once in AI DJ candidates", 1, djMatches.size)
        assertEquals(3, djMatches.single().playCount)
        assertEquals("local:ms:42", djMatches.single().key)
        assertEquals(song42, djMatches.single().localTrack)
    }

    // ── TC-BUG-012B: Boundary / Edge Oracle (colliding occurrence hashes, permission loss, never by title) ──

    @Test
    fun tcBug012B_collidingOccurrenceHashesSelectNoUnrelatedFileAndStayUnavailable() {
        // Construct two distinct occurrence keys with identical Java String.hashCode():
        // "Aa" and "BB" both have hashCode() == 2112.
        val collidingKeyA = "occ-Aa"
        val collidingKeyB = "occ-BB"
        assertEquals(
            TrackIdentity.occurrenceHashOf(collidingKeyA),
            TrackIdentity.occurrenceHashOf(collidingKeyB),
        )
        val sharedHash = TrackIdentity.occurrenceHashOf(collidingKeyA)

        val trackA = deviceTrack(101L, "Studio Cut", "Artist A")
        val trackB = deviceTrack(202L, "Live Cut", "Artist B")
        val itemA = LocalItem(collidingKeyA, trackA.uri.toString(), trackA.title, trackA.artist, trackA.album, 180_000L, "")
        val itemB = LocalItem(collidingKeyB, trackB.uri.toString(), trackB.title, trackB.artist, trackB.album, 180_000L, "")

        val ctx = TrackIdentity.ResolutionContext(
            localTracks = listOf(trackA, trackB),
            playlistItems = listOf(itemA, itemB),
            hasAudioPermission = true,
        )

        assertEquals(TrackIdentity.LegacyProof.Ambiguous, ctx.proveLegacyHash(sharedHash))

        val legacyListen = ListenHistory.Listen(
            atMs = now - 600_000L,
            key = "local:$sharedHash",
            title = "Studio Cut",
            artist = "Artist A",
            album = "Album",
            cover = "",
            playedMs = 180_000L,
            source = ListenHistory.Source.LOCAL,
        )
        val norm = TrackIdentity.normalizeListen(legacyListen, ctx)
        assertTrue(norm.ambiguousLegacyHash)
        assertEquals("local:$sharedHash", norm.canonicalKey)

        // Neither trackA nor trackB may be guessed on a hash collision.
        val resolved = TrackIdentity.resolveLocalTrack(
            key = legacyListen.key,
            ctx = ctx,
        )
        assertNull("Colliding legacy occurrence hash must retain unavailable state", resolved)

        val generatedItem = GeneratedTrackItem(
            key = legacyListen.key,
            title = legacyListen.title,
            artist = legacyListen.artist,
            album = legacyListen.album,
            coverUri = "",
        )
        assertNull(GeneratedPlaybackEngine.resolveLocalTrack(generatedItem, ctx))
    }

    @Test
    fun tcBug012B_permissionLossRetainsUnavailableStateEvenWithCachedLocalTrackOrPlaylistProof() {
        val song42 = deviceTrack(42L, "Device Track", "Local Band")
        val occ = LocalItem.of(song42)

        val noPermCtx = TrackIdentity.ResolutionContext(
            localTracks = listOf(song42), // e.g. still lingering in GuestListening.recent
            playlistItems = listOf(occ),
            hasAudioPermission = false,
        )

        // Explicit mediaStoreId, explicit content:// URI, legacy playlist proof, AND cached localTrack
        // must all refuse resolution when audio permission disappears.
        assertNull(
            TrackIdentity.resolveLocalTrack(
                key = "local:ms:42",
                mediaUri = song42.uri.toString(),
                mediaStoreId = 42L,
                cachedLocalTrack = song42,
                ctx = noPermCtx,
            ),
        )
        assertNull(
            TrackIdentity.resolveLocalTrack(
                key = "local:${occ.toTrack().id}",
                ctx = noPermCtx,
            ),
        )

        // AI DJ must not attach an unpermitted content:// LocalTrack.
        val listen = ListenHistory.Listen(
            atMs = now - 600_000L,
            key = "local:${occ.toTrack().id}",
            title = song42.title,
            artist = song42.artist,
            album = song42.album,
            cover = "",
            playedMs = 180_000L,
            source = ListenHistory.Source.LOCAL,
            mediaUri = song42.uri.toString(),
            mediaStoreId = 42L,
        )
        val candidates = PromptDjEngine.buildCandidates(
            listens = listOf(listen),
            isGuest = true,
            guestRecent = listOf(song42),
            localFiles = listOf(song42),
            playlistItems = listOf(occ),
            hasAudioPermission = false,
            zone = zone,
        )
        assertEquals(1, candidates.size)
        assertNull("Unpermitted content:// track must stay unavailable in AI DJ", candidates.single().localTrack)

        // Meanwhile an app-private file:// download still resolves without audio permission.
        val downloadFile = File("/tmp/offline_song.ogg")
        val downloadTrack = LocalTrack(
            id = 900_000_001L,
            uri = Uri.fromFile(downloadFile),
            title = "Downloaded Song",
            artist = "Offline Band",
            album = "Offline",
            durationMs = 200_000L,
            artUri = Uri.EMPTY,
        )
        val downloadCtx = TrackIdentity.ResolutionContext(
            localTracks = listOf(song42, downloadTrack),
            hasAudioPermission = false,
        )
        assertEquals(
            downloadTrack,
            TrackIdentity.resolveLocalTrack(
                key = "local:uri:${downloadTrack.uri}",
                mediaUri = downloadTrack.uri.toString(),
                ctx = downloadCtx,
            ),
        )
    }

    @Test
    fun tcBug012B_neverInfersIdentityByTitleOrArtistAlone() {
        val studio = deviceTrack(501L, "Intro", "Same Artist", "Album One")
        val acoustic = deviceTrack(502L, "Intro", "Same Artist", "Album Two")

        val listens = listOf(
            ListenHistory.Listen(
                atMs = now - 2_000_000L,
                key = "local:501",
                title = "Intro",
                artist = "Same Artist",
                album = "Album One",
                cover = "",
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                mediaUri = studio.uri.toString(),
                mediaStoreId = 501L,
            ),
            ListenHistory.Listen(
                atMs = now - 1_000_000L,
                key = "local:502",
                title = "Intro",
                artist = "Same Artist",
                album = "Album Two",
                cover = "",
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                mediaUri = acoustic.uri.toString(),
                mediaStoreId = 502L,
            ),
        )

        val ctx = TrackIdentity.ResolutionContext(localTracks = listOf(studio, acoustic), hasAudioPermission = true)
        val wrapped = WrappedEngine.compute(listens, WrappedPeriod.WEEK, isGuest = true, nowMs = now, zone = zone, identityContext = ctx)
        assertEquals("Distinct recordings with identical title+artist must NOT collapse by title", 2, wrapped.uniqueTracks)

        // An unproved listen with the same title/artist must NOT resolve to either studio or acoustic.
        val orphan = ListenHistory.Listen(
            atMs = now - 500_000L,
            key = "local:999999",
            title = "Intro",
            artist = "Same Artist",
            album = "Album One",
            cover = "",
            playedMs = 180_000L,
            source = ListenHistory.Source.LOCAL,
        )
        assertNull(TrackIdentity.resolveLocalTrack(key = orphan.key, ctx = ctx))
    }

    @Test(expected = IllegalArgumentException::class)
    fun tcBug012B_strictListenParserRejectsNegativeMediaStoreId() {
        val bad = """{"at":1700000000000,"key":"local:1","title":"Song","artist":"A","album":"","cover":"","ms":60000,"src":"LOCAL","artists":["A"],"trackId":"","mediaStoreId":-5}"""
        ListenHistory.parseLineStrict(bad)
    }

    @Test
    fun tcBug012B_playlistOccurrenceHashCollidingWithUnrelatedMediaStoreIdStaysAmbiguous() {
        val occKey = "occ-collision-with-mediastore"
        val occHash = TrackIdentity.occurrenceHashOf(occKey)
        val playlistFile = deviceTrack(777L, "Playlist Song", "Band P")
        val unrelatedMediaStoreFile = deviceTrack(occHash, "Unrelated MediaStore Song", "Band M")
        val item = LocalItem(occKey, playlistFile.uri.toString(), playlistFile.title, playlistFile.artist, playlistFile.album, 180_000L, "")

        val ctx = TrackIdentity.ResolutionContext(
            localTracks = listOf(playlistFile, unrelatedMediaStoreFile),
            playlistItems = listOf(item),
            hasAudioPermission = true,
        )
        assertEquals(TrackIdentity.LegacyProof.Ambiguous, ctx.proveLegacyHash(occHash))
        assertNull(
            "Legacy hash matching both a playlist occurrence and an unrelated MediaStore ID must stay unavailable",
            TrackIdentity.resolveLocalTrack(key = "local:$occHash", ctx = ctx),
        )
    }

    @Test
    fun tcBug012A_localPrefixedMediaStoreUriCollapsesConsistentlyToCanonicalMediaStoreKey() {
        val prefixed = "local:content://media/external/audio/media/42"
        assertEquals("local:ms:42", TrackIdentity.canonicalKeyFromUri(prefixed))
        val listen = ListenHistory.Listen(
            atMs = now - 300_000L,
            key = prefixed,
            title = "Prefixed Song",
            artist = "Local Band",
            album = "Album",
            cover = "",
            playedMs = 180_000L,
            source = ListenHistory.Source.LOCAL,
            mediaUri = prefixed,
        )
        val norm = TrackIdentity.normalizeListen(listen)
        assertEquals("local:ms:42", norm.canonicalKey)
        assertEquals(42L, norm.mediaStoreId)
        assertEquals("content://media/external/audio/media/42", norm.mediaUri)
    }

    @Test
    fun tcBug012B_dailyMixRetainsUnpermittedGuestSupplementRowsWithNullLocalTrack() {
        val tracks = (1L..4L).map { id -> deviceTrack(id, "Track $id", "Artist $id") }
        val noPermCtx = TrackIdentity.ResolutionContext(
            localTracks = tracks,
            hasAudioPermission = false,
        )
        val snap = DailyMixEngine.generate(
            listens = emptyList(),
            isGuest = true,
            nowMs = now,
            zone = zone,
            guestSupplement = tracks,
            identityContext = noPermCtx,
        )
        val daylist = snap.daylist
        assertNotNull(daylist)
        assertTrue(daylist!!.tracks.isNotEmpty())
        assertTrue(
            "Unpermitted content:// tracks must retain unavailable state (localTrack == null)",
            daylist.tracks.all { it.localTrack == null },
        )
    }

    @Test
    fun tcBug012A_listeningBackupRoundTripPreservesAdditiveMediaIdentityAndLegacyLines() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ListenHistory.init(ctx)
        LocalPlaylists.init(ctx)
        try {
            val withMedia = ListenHistory.Listen(
                atMs = now - 2_000_000L,
                key = "local:123456",
                title = "Playlist Song",
                artist = "Local Band",
                album = "Local Album",
                cover = "",
                playedMs = 180_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf("Local Band"),
                mediaUri = "content://media/external/audio/media/42",
                mediaStoreId = 42L,
            )
            val legacy = ListenHistory.Listen(
                atMs = now - 1_000_000L,
                key = "local:999",
                title = "Legacy Song",
                artist = "Old Band",
                album = "Old Album",
                cover = "",
                playedMs = 120_000L,
                source = ListenHistory.Source.LOCAL,
                artists = listOf("Old Band"),
            )
            ListenHistory.importListens(listOf(withMedia, legacy), guest = true, replace = true)
            val snapshot = ListeningBackup.createSnapshot(ctx, isGuest = true)
            val archiveBytes = ListeningBackup.encrypt(snapshot, "bug012-pass", iterations = 10_000)

            ListenHistory.importListens(emptyList(), guest = true, replace = true)
            assertTrue(ListenHistory.allGuest().isEmpty())

            val decrypted = ListeningBackup.decrypt(archiveBytes, "bug012-pass")
            ListeningBackup.restoreSnapshot(ctx, decrypted, isGuest = true, mode = BackupRestoreMode.REPLACE)
            val restored = ListenHistory.allGuest()
            assertEquals(2, restored.size)
            assertEquals(withMedia, restored.first { it.key == "local:123456" })
            assertEquals(legacy, restored.first { it.key == "local:999" })
        } finally {
            ListenHistory.importListens(emptyList(), guest = true, replace = true)
        }
    }
}
