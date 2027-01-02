package com.music.spotui.data.local

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryHygieneEngineTest {

    @Test
    fun normalizeTitlePreservesDistinctEditionsLikeLiveRadioEditAndRemastered() {
        val studio = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody")
        val live = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody (Live)")
        val radioEdit = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody - Radio Edit")
        val remaster = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody (Remastered 2011)")

        assertEquals("bohemian rhapsody", studio)
        assertNotEquals(studio, live)
        assertNotEquals(studio, radioEdit)
        assertNotEquals(studio, remaster)
        // Case/punctuation differences alone still normalize cleanly.
        assertEquals(studio, LibraryHygieneEngine.normalizeTitle("  Bohemian   Rhapsody! "))
    }

    @Test
    fun auditPreservesLiveAndRemasterVariantsAndIgnoresUnknownUriErrors() {
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L
        val recentMs = now - 10L * 86_400_000L

        val playlist = LocalPlaylist(
            id = "p1",
            name = "Road Trip",
            createdAt = now,
            items = listOf(
                LocalItem("k1", "file:///music/dreams.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Exact duplicate (same title/artist/duration) -> flagged
                LocalItem("k2", "file:///music/dreams_copy.flac", "dreams!", "Fleetwood Mac", "Rumours", 257_500L, ""),
                // Distinct Live & Remastered editions -> MUST NOT be flagged as duplicates
                LocalItem("k_live", "file:///music/dreams_live.flac", "Dreams (Live)", "Fleetwood Mac", "Live", 290_000L, ""),
                LocalItem("k_remaster", "file:///music/dreams_2004.flac", "Dreams (Remastered 2004)", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Confirmed missing file -> flagged
                LocalItem("k3", "file:///music/deleted.mp3", "Ghost Track", "Unknown", "", 180_000L, ""),
                // Permission/provider error (UNKNOWN) -> MUST NOT be flagged as missing
                LocalItem("k4", "content://media/external/audio/media/999", "Permission Gated", "Artist", "", 200_000L, ""),
            ),
        )

        val offline = listOf(
            OfflineTrack(
                trackId = "t_stale", title = "Forgotten Song", artist = "Old Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "a.ogg", cover = "", source = "ext",
                verified = true, bytes = 10L * 1024L * 1024L, addedAt = oldMs,
            ),
            OfflineTrack(
                trackId = "t_played", title = "Played Song", artist = "Fav Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "b.ogg", cover = "", source = "ext",
                verified = true, bytes = 8L * 1024L * 1024L, addedAt = oldMs,
            ),
            OfflineTrack(
                trackId = "t_fresh", title = "Fresh Song", artist = "New Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "c.ogg", cover = "", source = "ext",
                verified = true, bytes = 5L * 1024L * 1024L, addedAt = recentMs,
            ),
        )

        val listens = listOf(
            ListenHistory.Listen(
                atMs = recentMs, key = "t_played", title = "Played Song", artist = "Fav Artist",
                album = "", cover = "", playedMs = 120_000L, source = ListenHistory.Source.DOWNLOAD,
                spotifyTrackId = "t_played",
            ),
        )

        val locals = listOf(
            LocalTrack(1L, Uri.parse("content://media/1"), "Dreams", "Fleetwood Mac", "Rumours", 257_000L, Uri.EMPTY, folder = "Music/A"),
            LocalTrack(2L, Uri.parse("content://media/2"), "Dreams", "Fleetwood Mac", "Rumours", 258_000L, Uri.EMPTY, folder = "Music/B"),
            LocalTrack(3L, Uri.parse("content://media/3"), "Dreams (Live)", "Fleetwood Mac", "Live", 258_000L, Uri.EMPTY, folder = "Music/C"),
        )

        val report = LibraryHygieneEngine.audit(
            playlists = listOf(playlist),
            offlineTracks = offline,
            localTracks = locals,
            listens = listens,
            isGuest = false,
            nowMs = now,
            uriPresence = { uri ->
                when (uri) {
                    "file:///music/deleted.mp3" -> UriPresence.MISSING
                    "content://media/external/audio/media/999" -> UriPresence.UNKNOWN
                    else -> UriPresence.EXISTS
                }
            },
        )

        assertEquals(listOf("k2"), report.duplicatePlaylistTracks.map { it.itemKey })
        // Different URIs with matching title/artist/duration must be POSSIBLE_METADATA, never EXACT_URI.
        assertEquals(emptyList<String>(), report.exactDuplicatePlaylistTracks.map { it.itemKey })
        assertEquals(listOf("k2"), report.possibleDuplicatePlaylistTracks.map { it.itemKey })
        assertEquals(listOf("k3"), report.missingPlaylistEntries.map { it.itemKey })
        assertEquals(listOf("t_stale"), report.staleDownloads.map { it.trackId })
        assertEquals(10L * 1024L * 1024L, report.reclaimableBytes)
        assertEquals(1, report.duplicateLocalFiles.size)
        assertEquals(2, report.duplicateLocalFiles.first().paths.size)
        assertTrue(report.healthScore in 1..99)
    }

    @Test
    fun separatesRepeatedCanonicalUriFromDistinctAlbumMetadataSuggestionsAndKeepsFirstOccurrence() {
        val now = 1_800_000_000_000L
        val playlist = LocalPlaylist(
            id = "p_sep",
            name = "Classics",
            createdAt = now,
            items = listOf(
                // Original first occurrence (#1)
                LocalItem("k1", "file:///music/dreams.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Repeated identical canonical URI (#2) -> EXACT_URI (first occurrence k1 kept)
                LocalItem("k2", "file:///music/dreams.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Different file, different album, 1s duration delta (#3) -> POSSIBLE_METADATA, never EXACT_URI
                LocalItem("k3", "file:///music/dreams_gh.flac", "Dreams", "Fleetwood Mac", "Greatest Hits", 258_000L, ""),
                // Clean & Explicit with missing duration (0ms) (#4, #5) -> never EXACT_URI
                LocalItem("k4", "file:///music/song_clean.mp3", "Midnight", "Artist X", "Album Clean", 0L, ""),
                LocalItem("k5", "file:///music/song_explicit.mp3", "Midnight", "Artist X", "Album Explicit", 0L, ""),
                // Live and Radio Edit -> distinct titles, NOT flagged at all
                LocalItem("k6", "file:///music/dreams_live.flac", "Dreams (Live)", "Fleetwood Mac", "Live 1977", 290_000L, ""),
                LocalItem("k7", "file:///music/dreams_radio.flac", "Dreams - Radio Edit", "Fleetwood Mac", "Single", 210_000L, ""),
            ),
        )

        val report = LibraryHygieneEngine.audit(
            playlists = listOf(playlist),
            offlineTracks = emptyList(),
            localTracks = emptyList(),
            listens = emptyList(),
            isGuest = true,
            nowMs = now,
        )

        assertEquals(listOf("k2"), report.exactDuplicatePlaylistTracks.map { it.itemKey })
        val exact = report.exactDuplicatePlaylistTracks.single()
        assertEquals(DuplicateMatchKind.EXACT_URI, exact.matchKind)
        assertEquals(2, exact.occurrenceIndex)
        assertEquals("Rumours", exact.album)
        assertEquals("Local file", exact.sourceLabel)
        assertEquals(257_000L, exact.durationMs)

        // Different-album 1s-delta (k3) and missing-duration (k5) are POSSIBLE_METADATA only; Live/Radio Edit unflagged.
        assertEquals(listOf("k3", "k5"), report.possibleDuplicatePlaylistTracks.map { it.itemKey })
        val diffAlbum = report.possibleDuplicatePlaylistTracks.first { it.itemKey == "k3" }
        assertEquals(DuplicateMatchKind.POSSIBLE_METADATA, diffAlbum.matchKind)
        assertEquals("Greatest Hits", diffAlbum.album)
        assertEquals(258_000L, diffAlbum.durationMs)
        assertEquals(3, diffAlbum.occurrenceIndex)

        val missingDur = report.possibleDuplicatePlaylistTracks.first { it.itemKey == "k5" }
        assertEquals(DuplicateMatchKind.POSSIBLE_METADATA, missingDur.matchKind)
        assertEquals("Album Explicit", missingDur.album)
        assertEquals(0L, missingDur.durationMs)
        assertEquals(5, missingDur.occurrenceIndex)
    }

    @Test
    fun guestModeSkipsOfflineDownloadAudit() {
        val now = 1_800_000_000_000L
        val oldMs = now - 100L * 86_400_000L
        val offline = listOf(
            OfflineTrack(
                trackId = "t_stale", title = "Forgotten Song", artist = "Old Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "a.ogg", cover = "", source = "ext",
                verified = true, bytes = 12L * 1024L * 1024L, addedAt = oldMs,
            ),
        )

        val guestReport = LibraryHygieneEngine.audit(
            playlists = emptyList(),
            offlineTracks = offline,
            localTracks = emptyList(),
            listens = emptyList(),
            isGuest = true,
            nowMs = now,
        )

        assertEquals(0, guestReport.staleDownloads.size)
        assertEquals(0L, guestReport.reclaimableBytes)
        assertEquals(100, guestReport.healthScore)
    }

    @Test
    fun bug022A_unreadableMalformedTruncatedOrUnverifiedHistoryProtects90DayDownloadAndRefusesSpotless() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        val dir = File(ctx.cacheDir, "bug022a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val oldMs = System.currentTimeMillis() - 90L * 86_400_000L
        val oldDownload = OfflineTrack(
            trackId = "t_90day",
            title = "Ninety Day Track",
            artist = "Archive Artist",
            album = "Album",
            albumId = "alb1",
            durationMs = 200_000L,
            coverUrl = "",
            file = "t_90day.ogg",
            cover = "",
            source = "ext",
            verified = true,
            bytes = 12L * 1024L * 1024L,
            addedAt = oldMs,
        )

        try {
            // Prepare healthy playlist store, media permission, and offline store with 90-day download.
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            File(offlineDir, "audio").apply { mkdirs() }
            File(offlineDir, "audio/t_90day.ogg").writeBytes(ByteArray(16) { 1 })
            File(offlineDir, "index.json").writeText(
                org.json.JSONArray().put(oldDownload.toJson()).toString(),
            )
            OfflineStore.load(offlineDir)
            assertTrue(OfflineStore.isIndexHealthy())
            assertTrue(OfflineStore.tracks.containsKey("t_90day"))

            LibraryHygieneEngine.hasMediaPermissionForTest = { true }
            LibraryHygieneEngine.localTracksProviderForTest = { emptyList() }
            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug022a"))
            val historyFile = File(filesDir, "listen_history.jsonl")

            // 1. Unreadable history via IOException on regular file -> READ_ERROR, 0 stale candidates, not spotless.
            historyFile.writeText(
                ListenHistory.serialize(
                    ListenHistory.Listen(oldMs, "other", "Other", "Artist", "", "", 60_000L, ListenHistory.Source.LOCAL),
                ) + "\n",
            )
            ListenHistory.readBytesForTest = { throw IOException("EACCES: unreadable history") }
            val unreadableReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.READ_ERROR, unreadableReport.scanHealth.listenHistory)
            assertTrue(unreadableReport.isIncomplete)
            assertFalse(unreadableReport.isSpotless)
            assertTrue("Unreadable history must yield zero stale download candidates", unreadableReport.staleDownloads.isEmpty())
            assertTrue(unreadableReport.downloadsProtected)
            assertEquals(0L, unreadableReport.reclaimableBytes)
            ListenHistory.readBytesForTest = null

            // 2. Malformed line inside history -> CORRUPTED_LINES, downloads protected.
            val validLine = ListenHistory.serialize(
                ListenHistory.Listen(oldMs, "other", "Other", "Artist", "", "", 60_000L, ListenHistory.Source.LOCAL),
            )
            historyFile.writeText("$validLine\n{malformed-json-line\n")
            val malformedReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.CORRUPTED_LINES, malformedReport.scanHealth.listenHistory)
            assertEquals(1, malformedReport.scanHealth.malformedHistoryLines)
            assertTrue(malformedReport.isIncomplete)
            assertFalse(malformedReport.isSpotless)
            assertTrue(malformedReport.staleDownloads.isEmpty())
            assertTrue(malformedReport.downloadsProtected)

            // 3. Truncated trailing record (no newline + partial JSON) -> TRUNCATED, downloads protected.
            historyFile.writeText("$validLine\n{\"at\":1700000000000,\"key\":\"cut")
            val truncatedReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.TRUNCATED, truncatedReport.scanHealth.listenHistory)
            assertTrue(truncatedReport.isIncomplete)
            assertFalse(truncatedReport.isSpotless)
            assertTrue(truncatedReport.staleDownloads.isEmpty())
            assertTrue(truncatedReport.downloadsProtected)

            // 4. Unverified ownership (BUG-003/004 session unverified) -> UNVERIFIED_OWNERSHIP, downloads protected.
            historyFile.writeText("$validLine\n")
            ListenHistory.markSessionUnverified()
            val unverifiedReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.UNVERIFIED_OWNERSHIP, unverifiedReport.scanHealth.listenHistory)
            assertTrue(unverifiedReport.isIncomplete)
            assertFalse(unverifiedReport.isSpotless)
            assertTrue(unverifiedReport.staleDownloads.isEmpty())
            assertTrue(unverifiedReport.downloadsProtected)

            // 5. Healthy history + corrupt OfflineStore index -> offlineIndex READ_ERROR, downloads protected.
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug022a"))
            historyFile.writeText("$validLine\n")
            File(offlineDir, "index.json").writeText("{corrupt index")
            File(offlineDir, "index.json.bak").writeText(org.json.JSONArray().put(oldDownload.toJson()).toString())
            OfflineStore.load(offlineDir)
            assertFalse(OfflineStore.isIndexHealthy())
            val corruptIndexReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.READ_ERROR, corruptIndexReport.scanHealth.offlineIndex)
            assertTrue(corruptIndexReport.isIncomplete)
            assertFalse(corruptIndexReport.isSpotless)
            assertTrue(corruptIndexReport.staleDownloads.isEmpty())
            assertTrue(corruptIndexReport.downloadsProtected)

            // 6. Control: when all sources are healthy, the genuinely unplayed 90-day download IS surfaced.
            File(offlineDir, "index.json").writeText(org.json.JSONArray().put(oldDownload.toJson()).toString())
            OfflineStore.load(offlineDir)
            assertTrue(OfflineStore.isIndexHealthy())
            val healthyReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertFalse(healthyReport.isIncomplete)
            assertEquals(listOf("t_90day"), healthyReport.staleDownloads.map { it.trackId })
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksProviderForTest = null
            ListenHistory.readBytesForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug022B_deniedMediaPermissionRunsPlaylistOnlyPartialScanAndProtectsDownloads() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        val dir = File(ctx.cacheDir, "bug022b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val oldMs = System.currentTimeMillis() - 90L * 86_400_000L
        val oldDownload = OfflineTrack(
            trackId = "t_protected",
            title = "Protected Download",
            artist = "Artist",
            album = "Album",
            albumId = "alb2",
            durationMs = 210_000L,
            coverUrl = "",
            file = "t_protected.ogg",
            cover = "",
            source = "ext",
            verified = true,
            bytes = 9L * 1024L * 1024L,
            addedAt = oldMs,
        )

        try {
            // Seed accessible playlist with one exact duplicate + healthy history + 90-day download.
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            val dupTrack = LocalTrack(
                id = 1L,
                uri = Uri.parse("content://media/external/audio/media/501"),
                title = "Repeat Song",
                artist = "Band",
                album = "Record",
                durationMs = 195_000L,
                artUri = Uri.EMPTY,
            )
            LocalPlaylists.createWithItems("Accessible Playlist", listOf(dupTrack, dupTrack)).getOrThrow()

            File(offlineDir, "audio").apply { mkdirs() }
            File(offlineDir, "audio/t_protected.ogg").writeBytes(ByteArray(16) { 2 })
            File(offlineDir, "index.json").writeText(org.json.JSONArray().put(oldDownload.toJson()).toString())
            OfflineStore.load(offlineDir)

            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug022b"))
            File(filesDir, "listen_history.jsonl").writeText(
                ListenHistory.serialize(
                    ListenHistory.Listen(oldMs, "other2", "Other2", "Artist", "", "", 60_000L, ListenHistory.Source.LOCAL),
                ) + "\n",
            )

            // Deny media permission while playlists remain accessible.
            LibraryHygieneEngine.hasMediaPermissionForTest = { false }
            LibraryHygieneEngine.localTracksProviderForTest = { error("Should not query MediaStore when permission denied") }

            val report = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.OK, report.scanHealth.playlists)
            assertEquals(HygieneSourceHealth.PERMISSION_DENIED, report.scanHealth.localMedia)
            assertEquals(HygieneSourceHealth.OK, report.scanHealth.listenHistory)
            assertTrue("Scan must be labelled partial/incomplete", report.isIncomplete)
            assertFalse("Partial scan must never be reported spotless", report.isSpotless)
            assertEquals(1, report.scannedPlaylists)
            assertEquals(1, report.duplicatePlaylistTracks.size)
            assertTrue("Permission-gated content://media URI must not be flagged missing", report.missingPlaylistEntries.isEmpty())
            assertEquals(0, report.scannedLocalFiles)
            assertTrue("Offline downloads must stay protected during partial scan", report.staleDownloads.isEmpty())
            assertTrue(report.downloadsProtected)
            assertEquals(0L, report.reclaimableBytes)
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksProviderForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun reg002A_transientProviderFileNotFoundNeverAuthorizesRemovalAndPruneRequeries() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "reg002a_${System.nanoTime()}").apply { mkdirs() }
        val backingFile = File(dir, "live_audio.mp3").apply { writeBytes(ByteArray(32) { 7 }) }
        val authority = "com.music.spotui.test.flaky.${System.nanoTime()}"
        val flakyCalls = AtomicInteger(0)
        val flakyEmptyQueryCalls = AtomicInteger(0)

        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor? = when (uri.lastPathSegment) {
                "flaky_with_row" -> MatrixCursor(arrayOf(BaseColumns._ID)).apply { addRow(arrayOf(1L)) }
                "flaky_empty_query" -> MatrixCursor(arrayOf(BaseColumns._ID))
                "unverifiable_null_query" -> null
                "unverifiable_throwing_query" -> throw IllegalStateException("provider busy")
                "row_exists_open_always_fnf" -> MatrixCursor(arrayOf(BaseColumns._ID)).apply { addRow(arrayOf(2L)) }
                "authoritative_deleted" -> MatrixCursor(arrayOf(BaseColumns._ID))
                else -> null
            }

            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? = when (uri.lastPathSegment) {
                "flaky_with_row" -> {
                    if (flakyCalls.incrementAndGet() == 1) {
                        throw FileNotFoundException("transient first-open failure")
                    }
                    AssetFileDescriptor(
                        ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY),
                        0L,
                        AssetFileDescriptor.UNKNOWN_LENGTH,
                    )
                }
                "flaky_empty_query" -> {
                    if (flakyEmptyQueryCalls.incrementAndGet() == 1) {
                        throw FileNotFoundException("transient first-open failure")
                    }
                    AssetFileDescriptor(
                        ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY),
                        0L,
                        AssetFileDescriptor.UNKNOWN_LENGTH,
                    )
                }
                "unverifiable_null_query",
                "unverifiable_throwing_query",
                "row_exists_open_always_fnf",
                "authoritative_deleted",
                -> throw FileNotFoundException("not found")
                else -> throw FileNotFoundException("unknown")
            }

            override fun getType(uri: Uri): String? = "audio/mpeg"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        }
        provider.attachInfo(ctx, ProviderInfo().apply { this.authority = authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)

        val plFile = File(dir, "local_playlists.json")
        try {
            // 1. Flaky provider: fails first open with FileNotFoundException, succeeds on retry -> EXISTS, never MISSING.
            assertEquals(
                UriPresence.EXISTS,
                LibraryHygieneEngine.checkUriPresence(ctx, "content://$authority/flaky_with_row"),
            )
            assertEquals(2, flakyCalls.get())

            assertEquals(
                UriPresence.EXISTS,
                LibraryHygieneEngine.checkUriPresence(ctx, "content://$authority/flaky_empty_query"),
            )
            assertEquals(2, flakyEmptyQueryCalls.get())

            // 2. Unverifiable FileNotFoundException (null query, throwing query, or row still present) -> UNKNOWN.
            assertEquals(
                UriPresence.UNKNOWN,
                LibraryHygieneEngine.checkUriPresence(ctx, "content://$authority/unverifiable_null_query"),
            )
            assertEquals(
                UriPresence.UNKNOWN,
                LibraryHygieneEngine.checkUriPresence(ctx, "content://$authority/unverifiable_throwing_query"),
            )
            assertEquals(
                UriPresence.UNKNOWN,
                LibraryHygieneEngine.checkUriPresence(ctx, "content://$authority/row_exists_open_always_fnf"),
            )

            // 3. Authoritative absence (0-row cursor + confirmed FNF on retry) -> MISSING.
            assertEquals(
                UriPresence.MISSING,
                LibraryHygieneEngine.checkUriPresence(ctx, "content://$authority/authoritative_deleted"),
            )

            // 4. Prune re-queries immediately before removing and preserves entries on EXISTS or UNKNOWN.
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            val tExistsNow = LocalTrack(1L, Uri.parse("content://$authority/exists_at_prune"), "Recovered", "Artist", "", 180_000L, Uri.EMPTY)
            val tUnknownNow = LocalTrack(2L, Uri.parse("content://$authority/unknown_at_prune"), "Uncertain", "Artist", "", 180_000L, Uri.EMPTY)
            val tConfirmedMissing = LocalTrack(3L, Uri.parse("content://$authority/authoritative_deleted"), "Deleted", "Artist", "", 180_000L, Uri.EMPTY)
            val pl = LocalPlaylists.createWithItems("Mix", listOf(tExistsNow, tUnknownNow, tConfirmedMissing)).getOrThrow()

            val staleEntries = pl.items.map { item ->
                MissingPlaylistEntry(pl.id, pl.name, item.key, item.title, item.artist, item.uri, UriPresence.MISSING)
            }
            val requeryCount = AtomicInteger(0)
            val removed = LibraryHygieneEngine.cleanMissingPlaylistEntries(ctx, staleEntries) { uri ->
                requeryCount.incrementAndGet()
                when {
                    uri.endsWith("exists_at_prune") -> UriPresence.EXISTS
                    uri.endsWith("unknown_at_prune") -> UriPresence.UNKNOWN
                    else -> UriPresence.MISSING
                }
            }

            assertEquals(3, requeryCount.get())
            assertEquals("Only confirmed-missing entry should be pruned", 1, removed.committed)
            assertEquals("Recovered and uncertain entries should be skipped", 2, removed.skipped)
            assertEquals(0, removed.failed)
            val remaining = LocalPlaylists.playlists[pl.id]!!.items.map { it.title }
            assertEquals(listOf("Recovered", "Uncertain"), remaining)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reg002B_readableParentDeletedLocalFileConfirmedMissingWhileUnreadableParentIsUnknown() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "reg002b_${System.nanoTime()}").apply { mkdirs() }
        val readableParent = File(dir, "music_dir").apply { mkdirs() }
        val deletedFile = File(readableParent, "gone.mp3").apply {
            writeBytes(ByteArray(16) { 3 })
            assertTrue(delete())
        }
        val missingParentFile = File(File(dir, "unmounted_parent"), "ghost.mp3")
        val plFile = File(dir, "local_playlists.json")

        try {
            assertEquals(UriPresence.MISSING, LibraryHygieneEngine.checkUriPresence(ctx, deletedFile.toURI().toString()))
            assertEquals(UriPresence.UNKNOWN, LibraryHygieneEngine.checkUriPresence(ctx, missingParentFile.toURI().toString()))

            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            LibraryHygieneEngine.hasMediaPermissionForTest = { true }
            LibraryHygieneEngine.localTracksProviderForTest = { emptyList() }

            val confirmedDeletedTrack = LocalTrack(
                id = 10L,
                uri = Uri.fromFile(deletedFile),
                title = "Confirmed Deleted",
                artist = "Artist",
                album = "",
                durationMs = 150_000L,
                artUri = Uri.EMPTY,
            )
            val unmountedTrack = LocalTrack(
                id = 11L,
                uri = Uri.fromFile(missingParentFile),
                title = "Unmounted Parent",
                artist = "Artist",
                album = "",
                durationMs = 150_000L,
                artUri = Uri.EMPTY,
            )
            val pl = LocalPlaylists.createWithItems("Local List", listOf(confirmedDeletedTrack, unmountedTrack)).getOrThrow()

            val beforeReport = LibraryHygieneEngine.scan(ctx, isGuest = true)
            assertEquals(listOf("Confirmed Deleted"), beforeReport.missingPlaylistEntries.map { it.title })
            assertEquals(UriPresence.MISSING, beforeReport.missingPlaylistEntries.single().presence)

            val removed = LibraryHygieneEngine.cleanMissingPlaylistEntries(ctx, beforeReport.missingPlaylistEntries)
            assertEquals(1, removed.committed)
            assertEquals(0, removed.skipped)
            assertEquals(0, removed.failed)

            // Consumer sees committed result: confirmed deleted entry gone, uncertain parent entry preserved.
            val afterReport = LibraryHygieneEngine.scan(ctx, isGuest = true)
            assertTrue(afterReport.missingPlaylistEntries.isEmpty())
            assertEquals(listOf("Unmounted Parent"), LocalPlaylists.playlists[pl.id]!!.items.map { it.title })
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksProviderForTest = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug023A_recencyUsesLaterOfAddedAndVerifiedLastPlayByStableId() {
        val now = 1_800_000_000_000L
        val dayMs = 86_400_000L
        val added90d = now - 90L * dayMs

        val offline = listOf(
            // 90d download last played 61d ago -> idle 61d >= 60d -> MUST qualify (ageDays = 61).
            OfflineTrack("t_played_61d", "Played 61d Ago", "Artist A", "", "", 200_000L, "", "a.ogg", "", "ext", true, 10_000_000L, added90d),
            // 90d download last played 1d ago -> idle 1d < 60d -> MUST NOT qualify.
            OfflineTrack("t_played_1d", "Played 1d Ago", "Artist B", "", "", 200_000L, "", "b.ogg", "", "ext", true, 9_000_000L, added90d),
            // 90d download with same title/artist as a different recently played track -> MUST qualify (stable ID only).
            OfflineTrack("t_same_title", "Shared Title", "Shared Artist", "", "", 200_000L, "", "c.ogg", "", "ext", true, 8_000_000L, added90d),
            // 90d download played 1d ago via local:<localIdOf> key -> MUST NOT qualify.
            OfflineTrack("t_local_key", "Local Key Track", "Artist D", "", "", 200_000L, "", "d.ogg", "", "ext", true, 7_000_000L, added90d),
            // 90d downloaded episode played 1d ago via episode:<id> key -> MUST NOT qualify.
            OfflineTrack("episode:ep_recent", "Recent Episode", "Show", "", "", 600_000L, "", "e.ogg", "", "ext", true, 6_000_000L, added90d),
        )

        val listens = listOf(
            ListenHistory.Listen(now - 61L * dayMs, "spotify:track:t_played_61d", "Played 61d Ago", "Artist A", "", "", 120_000L, ListenHistory.Source.DOWNLOAD, spotifyTrackId = "t_played_61d"),
            ListenHistory.Listen(now - 1L * dayMs, "spotify:track:t_played_1d", "Played 1d Ago", "Artist B", "", "", 120_000L, ListenHistory.Source.DOWNLOAD, spotifyTrackId = "t_played_1d"),
            // Different stable ID with matching title/artist must NOT protect t_same_title.
            ListenHistory.Listen(now - 1L * dayMs, "spotify:track:other_id", "Shared Title", "Shared Artist", "", "", 120_000L, ListenHistory.Source.SPOTIFY, spotifyTrackId = "other_id"),
            ListenHistory.Listen(now - 1L * dayMs, "local:${OfflineStore.localIdOf("t_local_key")}", "Local Key Track", "Artist D", "", "", 120_000L, ListenHistory.Source.DOWNLOAD),
            ListenHistory.Listen(now - 1L * dayMs, "episode:ep_recent", "Recent Episode", "Show", "", "", 120_000L, ListenHistory.Source.DOWNLOAD),
        )

        val report = LibraryHygieneEngine.audit(
            playlists = emptyList(),
            offlineTracks = offline,
            localTracks = emptyList(),
            listens = listens,
            isGuest = false,
            nowMs = now,
        )

        assertEquals(listOf("t_played_61d", "t_same_title"), report.staleDownloads.map { it.trackId })
        assertEquals(61, report.staleDownloads.first { it.trackId == "t_played_61d" }.ageDays)
        assertEquals(90, report.staleDownloads.first { it.trackId == "t_same_title" }.ageDays)
    }

    @Test
    fun bug023B_exact60DayBoundaryFutureTimestampYesterday5sPlayAndCompactedCoverage() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        val dir = File(ctx.cacheDir, "bug023b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val now = 1_800_000_000_000L
        val dayMs = 86_400_000L
        val exact60d = now - LibraryHygieneEngine.STALE_WINDOW_MS

        // Part 1: Pure boundary + future timestamp checks on snapshotted clock.
        val boundaryTracks = listOf(
            // Exactly 60d idle (unplayed) -> qualifies.
            OfflineTrack("t_exact_added", "Exact Added", "A", "", "", 180_000L, "", "1.ogg", "", "ext", true, 5_000_000L, exact60d),
            // 1ms younger than 60d (unplayed) -> does NOT qualify.
            OfflineTrack("t_younger_1ms", "1ms Younger", "A", "", "", 180_000L, "", "2.ogg", "", "ext", true, 5_000_000L, exact60d + 1L),
            // 90d old, last played exactly 60d ago -> qualifies.
            OfflineTrack("t_exact_play", "Exact Play", "A", "", "", 180_000L, "", "3.ogg", "", "ext", true, 5_000_000L, now - 90L * dayMs),
            // 90d old, last played 1ms younger than 60d ago -> does NOT qualify.
            OfflineTrack("t_play_younger_1ms", "Play 1ms Younger", "A", "", "", 180_000L, "", "4.ogg", "", "ext", true, 5_000_000L, now - 90L * dayMs),
            // Future addedAt -> unknown, does NOT qualify.
            OfflineTrack("t_future_added", "Future Added", "A", "", "", 180_000L, "", "5.ogg", "", "ext", true, 5_000_000L, now + 1_000L),
            // 90d old with future lastPlayAt -> unknown, does NOT qualify.
            OfflineTrack("t_future_play", "Future Play", "A", "", "", 180_000L, "", "6.ogg", "", "ext", true, 5_000_000L, now - 90L * dayMs),
            // Missing addedAt (0L) -> unknown, does NOT qualify.
            OfflineTrack("t_zero_added", "Zero Added", "A", "", "", 180_000L, "", "7.ogg", "", "ext", true, 5_000_000L, 0L),
        )
        val boundaryListens = listOf(
            ListenHistory.Listen(exact60d, "t_exact_play", "Exact Play", "A", "", "", 60_000L, ListenHistory.Source.DOWNLOAD, spotifyTrackId = "t_exact_play"),
            ListenHistory.Listen(exact60d + 1L, "t_play_younger_1ms", "Play 1ms Younger", "A", "", "", 60_000L, ListenHistory.Source.DOWNLOAD, spotifyTrackId = "t_play_younger_1ms"),
            ListenHistory.Listen(now + 1_000L, "t_future_play", "Future Play", "A", "", "", 60_000L, ListenHistory.Source.DOWNLOAD, spotifyTrackId = "t_future_play"),
        )
        val boundaryReport = LibraryHygieneEngine.audit(
            playlists = emptyList(),
            offlineTracks = boundaryTracks,
            localTracks = emptyList(),
            listens = boundaryListens,
            isGuest = false,
            nowMs = now,
        )
        assertEquals(
            setOf("t_exact_added", "t_exact_play"),
            boundaryReport.staleDownloads.map { it.trackId }.toSet(),
        )
        assertTrue(boundaryReport.staleDownloads.all { it.ageDays == 60 })

        // Part 2: End-to-end yesterday's 5s play protects 90d download without polluting 30s analytics,
        // and compacted history coverage protects downloads as unknown/truncated.
        val shortPlayed90d = OfflineTrack("t_5s_play", "Short Play Track", "Artist", "", "", 200_000L, "", "s1.ogg", "", "ext", true, 12_000_000L, now - 90L * dayMs)
        val unplayed90d = OfflineTrack("t_unplayed_90d", "Unplayed Track", "Artist", "", "", 200_000L, "", "s2.ogg", "", "ext", true, 11_000_000L, now - 90L * dayMs)
        try {
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            File(offlineDir, "audio").apply { mkdirs() }
            File(offlineDir, "audio/s1.ogg").writeBytes(ByteArray(16) { 1 })
            File(offlineDir, "audio/s2.ogg").writeBytes(ByteArray(16) { 2 })
            File(offlineDir, "index.json").writeText(
                org.json.JSONArray().put(shortPlayed90d.toJson()).put(unplayed90d.toJson()).toString(),
            )
            OfflineStore.load(offlineDir)

            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug023b"))
            LibraryHygieneEngine.hasMediaPermissionForTest = { true }
            LibraryHygieneEngine.localTracksProviderForTest = { emptyList() }
            LibraryHygieneEngine.clockForTest = { now }

            // Simulate a 5-second playback yesterday via ListenTracker -> records playback start only, NOT a 30s listen.
            var elapsed = 1_000L
            val yesterday = now - dayMs
            val tracker = com.music.spotui.di.ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { yesterday },
                currentOwnerKey = { "acct_bug023b" },
                requireVerifiedOwner = true,
                onRecordForOwner = { listen, guest, ownerKey ->
                    ListenHistory.record(listen, guest = guest, expectedOwnerKey = ownerKey)
                },
                onPlaybackStart = { _, song, _, atMs, guest, ownerKey ->
                    ListenHistory.recordPlaybackStart(song.spotifyTrackId, atMs = atMs, guest = guest, expectedOwnerKey = ownerKey)
                },
            )
            val song5s = com.music.spotui.data.entity.SongsModel(
                id = 1, title = "Short Play Track", album = "", singer = "Artist",
                coverUri = "", url = "spotify:track:t_5s_play", spotifyTrackId = "t_5s_play",
            )
            tracker.update("local:${OfflineStore.localIdOf("t_5s_play")}", song5s, ListenHistory.Source.DOWNLOAD, isPlaying = true, isGuest = false)
            elapsed += 5_000L // Only 5 seconds (< 30s MIN_PLAYED_MS)
            tracker.update("local:${OfflineStore.localIdOf("t_5s_play")}", song5s, ListenHistory.Source.DOWNLOAD, isPlaying = false, isGuest = false)

            // 30s analytics must NOT contain the 5s play, while playbackStarts records it.
            assertTrue("5s play must not pollute 30s analytics", ListenHistory.all().isEmpty())
            assertEquals(yesterday, ListenHistory.playbackStarts()["t_5s_play"])

            val scanAfter5s = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertFalse(scanAfter5s.isIncomplete)
            assertEquals(
                "Yesterday's 5s play must protect t_5s_play while t_unplayed_90d still qualifies",
                listOf("t_unplayed_90d"),
                scanAfter5s.staleDownloads.map { it.trackId },
            )

            // Compacted history coverage must be treated as unknown/truncated and protect all downloads.
            val historyFile = File(filesDir, "listen_history.jsonl")
            val lines = (1..5).map { idx ->
                ListenHistory.serialize(
                    ListenHistory.Listen(now - (100L - idx) * dayMs, "other_$idx", "Other $idx", "Artist", "", "", 60_000L, ListenHistory.Source.LOCAL),
                )
            }
            historyFile.writeText(lines.joinToString("\n", postfix = "\n"))
            val compacted = ListenHistory.compactIfNeeded(historyFile, maxEntries = 2, maxBytes = 4_096L)
            assertEquals(2, compacted?.size)

            val compactedScan = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(HygieneSourceHealth.TRUNCATED, compactedScan.scanHealth.listenHistory)
            assertTrue(compactedScan.isIncomplete)
            assertTrue(compactedScan.downloadsProtected)
            assertTrue("Compacted history coverage must protect downloads", compactedScan.staleDownloads.isEmpty())
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksProviderForTest = null
            LibraryHygieneEngine.clockForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug024A_reportsExactCommittedSkippedFailedAndActualBytesForPlaylistsAndDownloads() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug024a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L

        try {
            // 1. Playlist fixture: 3 selected rows -> 1 succeeds, 1 already removed elsewhere (skipped), 1 disk write fails (failed).
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            val baseTrack = LocalTrack(1L, Uri.parse("file:///music/a.flac"), "Track A", "Artist", "", 200_000L, Uri.EMPTY)
            val pl = LocalPlaylists.createWithItems("Dupe Mix", listOf(baseTrack, baseTrack, baseTrack, baseTrack)).getOrThrow()
            val selectedDups = pl.items.drop(1).mapIndexed { i, item ->
                DuplicatePlaylistEntry(pl.id, pl.name, item.key, item.title, item.artist, uri = item.uri, occurrenceIndex = i + 2)
            }
            assertEquals(3, selectedDups.size)

            // Remove row #2 elsewhere before commit.
            LocalPlaylists.removeVerified(pl.id, selectedDups[1].itemKey)

            // Make the 2nd playlist write (for row #3) fail with IOException.
            val plWriteCalls = AtomicInteger(0)
            LocalPlaylists.diskWriterForTest = { file, payload ->
                if (plWriteCalls.incrementAndGet() >= 2) {
                    throw IOException("ENOSPC simulated playlist write failure")
                }
                com.music.spotui.data.writeTextSafely(file, payload)
            }

            var plCommitted = 0
            var plSkipped = 0
            var plFailed = 0
            for (entry in selectedDups) {
                when (LocalPlaylists.removeVerified(entry.playlistId, entry.itemKey, expectedUri = entry.uri)) {
                    LocalPlaylists.RemovalStatus.REMOVED -> plCommitted++
                    LocalPlaylists.RemovalStatus.SKIPPED -> plSkipped++
                    LocalPlaylists.RemovalStatus.FAILED -> plFailed++
                }
            }
            LocalPlaylists.diskWriterForTest = null
            assertEquals(CleanupOutcome(committed = 1, skipped = 1, failed = 1, actualReclaimedBytes = 0L), CleanupOutcome(plCommitted, plSkipped, plFailed))
            // Original occurrence + failed row #3 must still be present.
            assertEquals(listOf(pl.items[0].key, selectedDups[2].itemKey), LocalPlaylists.playlists[pl.id]!!.items.map { it.key })

            // 2. Download fixture: 3 selected stale rows -> 1 succeeds (1024B actual), 1 removed elsewhere (skipped), 1 file delete fails (failed).
            File(offlineDir, "audio").apply { mkdirs() }
            val fOk = File(offlineDir, "audio/ok.ogg").apply { writeBytes(ByteArray(1024) { 1 }) }
            val fGone = File(offlineDir, "audio/gone.ogg").apply { writeBytes(ByteArray(512) { 2 }) }
            val fFail = File(offlineDir, "audio/fail.ogg").apply { writeBytes(ByteArray(2048) { 3 }) }
            val tOk = OfflineTrack("t_ok", "Ok", "A", "", "", 180_000L, "", "ok.ogg", "", "ext", true, 9_999L, oldMs)
            val tGone = OfflineTrack("t_gone", "Gone", "A", "", "", 180_000L, "", "gone.ogg", "", "ext", true, 512L, oldMs)
            val tFail = OfflineTrack("t_fail", "Fail", "A", "", "", 180_000L, "", "fail.ogg", "", "ext", true, 2048L, oldMs)
            File(offlineDir, "index.json").writeText(
                org.json.JSONArray().put(tOk.toJson()).put(tGone.toJson()).put(tFail.toJson()).toString(),
            )
            OfflineStore.load(offlineDir)

            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug024a"))
            LibraryHygieneEngine.hasMediaPermissionForTest = { true }
            LibraryHygieneEngine.localTracksProviderForTest = { emptyList() }
            LibraryHygieneEngine.clockForTest = { now }
            LibraryHygieneEngine.activePlaybackIdsForTest = { emptySet() }

            val scanReport = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(setOf("t_ok", "t_gone", "t_fail"), scanReport.staleDownloads.map { it.trackId }.toSet())

            // Remove t_gone elsewhere before cleanup commits.
            OfflineStore.removeVerified("t_gone")
            assertFalse(fGone.exists())

            // Fail deletion of fail.ogg while allowing ok.ogg to succeed in the same batch.
            OfflineStore.deleteFileForTest = { f ->
                if (f.name == "fail.ogg") false else f.delete()
            }

            val orderedEntries = listOf("t_ok", "t_gone", "t_fail").map { id ->
                scanReport.staleDownloads.first { it.trackId == id }
            }
            val dlOutcome = LibraryHygieneEngine.cleanStaleDownloads(ctx, orderedEntries)
            OfflineStore.deleteFileForTest = null

            assertEquals(
                CleanupOutcome(committed = 1, skipped = 1, failed = 1, actualReclaimedBytes = 1024L),
                dlOutcome,
            )
            assertFalse("Committed download must be removed from store", OfflineStore.tracks.containsKey("t_ok"))
            assertFalse("Committed audio file must be deleted", fOk.exists())
            assertTrue("Failed download must remain in store", OfflineStore.tracks.containsKey("t_fail"))
            assertTrue("Failed download audio file must remain intact on disk", fFail.exists())
        } finally {
            LocalPlaylists.diskWriterForTest = null
            OfflineStore.indexWriterForTest = null
            OfflineStore.deleteFileForTest = null
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksProviderForTest = null
            LibraryHygieneEngine.clockForTest = null
            LibraryHygieneEngine.activePlaybackIdsForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug024B_redownloadedReplacementAndPlayingDownloadRemainUntouched() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug024b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L

        try {
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            File(offlineDir, "audio").apply { mkdirs() }
            val fReplace = File(offlineDir, "audio/replace.ogg").apply { writeBytes(ByteArray(700) { 1 }) }
            val fPlaying = File(offlineDir, "audio/playing.ogg").apply { writeBytes(ByteArray(800) { 2 }) }
            val fStale = File(offlineDir, "audio/stale.ogg").apply { writeBytes(ByteArray(512) { 3 }) }
            val tReplace = OfflineTrack("t_replace", "Replace", "A", "", "", 180_000L, "", "replace.ogg", "", "ext", true, 700L, oldMs)
            val tPlaying = OfflineTrack("t_playing", "Playing", "A", "", "", 180_000L, "", "playing.ogg", "", "ext", true, 800L, oldMs)
            val tStale = OfflineTrack("t_stale", "Stale", "A", "", "", 180_000L, "", "stale.ogg", "", "ext", true, 512L, oldMs)
            File(offlineDir, "index.json").writeText(
                org.json.JSONArray().put(tReplace.toJson()).put(tPlaying.toJson()).put(tStale.toJson()).toString(),
            )
            OfflineStore.load(offlineDir)

            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug024b"))
            LibraryHygieneEngine.hasMediaPermissionForTest = { true }
            LibraryHygieneEngine.localTracksProviderForTest = { emptyList() }
            LibraryHygieneEngine.clockForTest = { now }
            LibraryHygieneEngine.activePlaybackIdsForTest = { emptySet() }

            val report = LibraryHygieneEngine.scan(ctx, isGuest = false)
            assertEquals(3, report.staleDownloads.size)

            LibraryHygieneEngine.clockForTest = { oldMs + LibraryHygieneEngine.STALE_WINDOW_MS - 1 }
            val tooYoung = LibraryHygieneEngine.cleanStaleDownloads(ctx, report.staleDownloads)
            assertEquals(0, tooYoung.committed)
            assertEquals(3, tooYoung.skipped)
            LibraryHygieneEngine.clockForTest = { now }

            // After scan: redownload t_replace with same trackId & newer addedAt, and start playing t_playing.
            val replacement = tReplace.copy(addedAt = now - 1_000L)
            OfflineStore.tracks["t_replace"] = replacement
            LibraryHygieneEngine.activePlaybackIdsForTest = { setOf("t_playing") }

            val outcome = LibraryHygieneEngine.cleanStaleDownloads(ctx, report.staleDownloads)
            assertEquals(
                CleanupOutcome(committed = 1, skipped = 2, failed = 0, actualReclaimedBytes = 512L),
                outcome,
            )
            assertEquals(replacement.addedAt, OfflineStore.tracks["t_replace"]?.addedAt)
            assertTrue("Redownloaded replacement audio must remain untouched", fReplace.exists())
            assertTrue("Currently playing download must remain in store", OfflineStore.tracks.containsKey("t_playing"))
            assertTrue("Currently playing download audio must remain untouched", fPlaying.exists())
            assertFalse("Genuinely stale download must be removed", OfflineStore.tracks.containsKey("t_stale"))
            assertFalse("Genuinely stale audio must be deleted", fStale.exists())
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksProviderForTest = null
            LibraryHygieneEngine.clockForTest = null
            LibraryHygieneEngine.activePlaybackIdsForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug026A_explicitRescanRefreshesMediaStoreAndReflectsAddedAndDeletedFiles() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug026a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val refreshFlags = mutableListOf<Boolean>()
        val storeTracks = mutableListOf(
            LocalTrack(1L, Uri.parse("content://media/external/audio/media/1"), "Dreams", "Fleetwood Mac", "Rumours", 257_000L, Uri.EMPTY, folder = "Music/A"),
        )
        var cached: List<LocalTrack>? = null

        try {
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            LibraryHygieneEngine.hasMediaPermissionForTest = { true }
            LibraryHygieneEngine.localTracksRefreshProviderForTest = { _, refresh ->
                refreshFlags += refresh
                if (refresh || cached == null) {
                    cached = storeTracks.toList()
                }
                cached!!
            }

            // 1. Initial explicit scan (refresh=true) -> 1 file, 0 duplicate groups.
            val first = LibraryHygieneEngine.scan(ctx, isGuest = true, refresh = true)
            assertEquals(1, first.scannedLocalFiles)
            assertEquals(0, first.duplicateLocalFiles.size)

            // 2. Add a duplicate file via MediaStore.
            storeTracks += LocalTrack(
                2L, Uri.parse("content://media/external/audio/media/2"), "Dreams", "Fleetwood Mac", "Rumours", 257_500L, Uri.EMPTY, folder = "Music/B",
            )
            // Control: cached read (refresh=false) would miss the added file; explicit rescan (refresh=true) reflects it immediately.
            val afterAdd = LibraryHygieneEngine.scan(ctx, isGuest = true, refresh = true)
            assertEquals(2, afterAdd.scannedLocalFiles)
            assertEquals(1, afterAdd.duplicateLocalFiles.size)

            // 3. Delete the duplicate file via MediaStore -> one rescan reflects deletion immediately.
            storeTracks.removeAt(1)
            val afterDelete = LibraryHygieneEngine.scan(ctx, isGuest = true, refresh = true)
            assertEquals(1, afterDelete.scannedLocalFiles)
            assertEquals(0, afterDelete.duplicateLocalFiles.size)
            assertEquals(listOf(true, true, true), refreshFlags)
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksRefreshProviderForTest = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleBoundaryUsesNewestEvidenceEvenWithoutHistory() {
        val window = LibraryHygieneEngine.STALE_WINDOW_MS
        val now = window + 100
        assertEquals(window, LibraryHygieneEngine.staleIdleMs(now, 100, null))
        assertEquals(null, LibraryHygieneEngine.staleIdleMs(now, 101, null))
        assertEquals(null, LibraryHygieneEngine.staleIdleMs(now, 100, 101))
        assertEquals(null, LibraryHygieneEngine.staleIdleMs(now, 100, now + 1))
    }

    @Test
    fun metadataMatchesDoNotChainAcrossDurationTolerance() {
        val items = listOf(180000L, 183000L, 186000L).map {
            LocalItem("$it", "file:///$it", "Title", "Artist", "", it, "")
        }
        val report = LibraryHygieneEngine.audit(
            listOf(LocalPlaylist("id", "test", items, 0)), emptyList(), emptyList(), emptyList(), true,
        )
        assertEquals("183000", report.duplicatePlaylistTracks.single().itemKey)
    }

    @Test
    fun duplicateCleanupRequiresSurvivingAnchor() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = File(ctx.cacheDir, "duplicates_${System.nanoTime()}.json")
        try {
            LocalPlaylists.resetForTest(file)
            val song = LocalTrack(1L, Uri.parse("file:///one.flac"), "One", "Artist", "", 1000L, Uri.EMPTY)
            val other = song.copy(uri = Uri.parse("file:///other.flac"))
            val list = LocalPlaylists.createWithItems("test", listOf(song, other, other)).getOrThrow()
            val selected = LibraryHygieneEngine.audit(
                listOf(list), emptyList(), emptyList(), emptyList(), isGuest = true,
            ).duplicatePlaylistTracks
            assertEquals(2, selected.size)
            val uncertain = LibraryHygieneEngine.cleanDuplicatePlaylistEntries(
                selected.take(1), uriPresence = { UriPresence.UNKNOWN },
            )
            assertEquals(0, uncertain.committed)
            LocalPlaylists.remove(list.id, list.items.first().key)
            val result = LibraryHygieneEngine.cleanDuplicatePlaylistEntries(selected.reversed(), uriPresence = { UriPresence.EXISTS })
            assertEquals(1, result.committed)
            assertEquals(1, result.skipped)
            assertEquals(list.items[1], LocalPlaylists.playlists.getValue(list.id).items.single())
            assertEquals(0, LibraryHygieneEngine.cleanDuplicatePlaylistEntries(selected, uriPresence = { UriPresence.EXISTS }).committed)
        } finally {
            file.delete()
        }
        Unit
    }

    @Test
    fun bug025A_300RemovalsFrom1000EntriesWritesAtMostOnePlaylistAndOneDownloadIndexSnapshotOffMainThread() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug025a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L

        try {
            // 1. Playlist batch: 1000 items, remove 300 duplicates -> AT MOST 1 disk write, off main thread.
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            val tracks = (0 until 1000).map { i ->
                val uri = if (i < 301) "file:///music/repeat.flac" else "file:///music/unique_$i.flac"
                LocalTrack(i.toLong(), Uri.parse(uri), "Track $i", "Artist", "Alb", 180_000L, Uri.EMPTY)
            }
            val pl = LocalPlaylists.createWithItems("Huge Playlist", tracks).getOrThrow()
            assertEquals(1000, pl.items.size)

            val dupEntries = pl.items.subList(1, 301).mapIndexed { idx, item ->
                DuplicatePlaylistEntry(pl.id, pl.name, item.key, item.title, item.artist, uri = item.uri, occurrenceIndex = idx + 2)
            }
            assertEquals(300, dupEntries.size)

            val plWrites = AtomicInteger(0)
            var plWriteOnMain = false
            LocalPlaylists.diskWriterForTest = { file, payload ->
                if (com.music.spotui.data.AppHttp.isMainThread()) plWriteOnMain = true
                plWrites.incrementAndGet()
                com.music.spotui.data.writeTextSafely(file, payload)
            }

            val plOutcome = LibraryHygieneEngine.cleanDuplicatePlaylistEntries(dupEntries)
            LocalPlaylists.diskWriterForTest = null
            assertEquals(CleanupOutcome(committed = 300, skipped = 0, failed = 0, actualReclaimedBytes = 0L), plOutcome)
            assertEquals("300 playlist removals must serialize at most 1 snapshot", 1, plWrites.get())
            assertFalse("Playlist serialization must not run on main thread", plWriteOnMain)
            assertEquals(700, LocalPlaylists.playlists[pl.id]!!.items.size)

            // 2. Download batch: 1000 downloads (300 stale selected) -> AT MOST 1 index snapshot, off main thread.
            val audioDir = File(offlineDir, "audio").apply { mkdirs() }
            val indexArr = org.json.JSONArray()
            val selectedStale = ArrayList<StaleDownloadEntry>(300)
            for (i in 0 until 1000) {
                val id = "dl_$i"
                val fileName = "$id.ogg"
                val isTarget = i < 300
                File(audioDir, fileName).writeBytes(ByteArray(64) { (i % 127).toByte() })
                val added = if (isTarget) oldMs else (now - 5L * 86_400_000L)
                val t = OfflineTrack(id, "DL $i", "A", "", "", 180_000L, "", fileName, "", "ext", true, 64L, added)
                indexArr.put(t.toJson())
                if (isTarget) {
                    selectedStale += StaleDownloadEntry(id, t.title, t.artist, t.bytes, 90, addedAt = added, file = fileName)
                }
            }
            File(offlineDir, "index.json").writeText(indexArr.toString())
            OfflineStore.load(offlineDir)

            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug025a"))
            LibraryHygieneEngine.clockForTest = { now }
            LibraryHygieneEngine.activePlaybackIdsForTest = { emptySet() }

            val idxWrites = AtomicInteger(0)
            var idxWriteOnMain = false
            OfflineStore.indexWriterForTest = { idx, json ->
                if (com.music.spotui.data.AppHttp.isMainThread()) idxWriteOnMain = true
                idxWrites.incrementAndGet()
                com.music.spotui.data.writeTextSafely(idx, json)
            }

            val dlOutcome = LibraryHygieneEngine.cleanStaleDownloads(ctx, selectedStale)
            OfflineStore.indexWriterForTest = null
            assertEquals(
                CleanupOutcome(committed = 300, skipped = 0, failed = 0, actualReclaimedBytes = 300L * 64L),
                dlOutcome,
            )
            assertEquals("300 download removals must persist at most 1 final index snapshot", 1, idxWrites.get())
            assertFalse("Download index serialization must not run on main thread", idxWriteOnMain)
            assertEquals(700, OfflineStore.tracks.size)
        } finally {
            LocalPlaylists.diskWriterForTest = null
            OfflineStore.indexWriterForTest = null
            LibraryHygieneEngine.clockForTest = null
            LibraryHygieneEngine.activePlaybackIdsForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug025B_cancelHalfwayThroughDeletionThenReopenReconcilesRemovedWithoutLosingRetained() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug025b_${System.nanoTime()}").apply { mkdirs() }
        val offlineDir = File(dir, "offline").apply { mkdirs() }
        val audioDir = File(offlineDir, "audio").apply { mkdirs() }
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L

        try {
            val indexArr = org.json.JSONArray()
            val entries = ArrayList<StaleDownloadEntry>(10)
            for (i in 0 until 10) {
                val id = "c_$i"
                val fileName = "$id.ogg"
                File(audioDir, fileName).writeBytes(ByteArray(512) { 1 })
                val t = OfflineTrack(id, "Track $i", "A", "", "", 180_000L, "", fileName, "", "ext", true, 512L, oldMs)
                indexArr.put(t.toJson())
                entries += StaleDownloadEntry(id, t.title, t.artist, t.bytes, 90, addedAt = oldMs, file = fileName)
            }
            File(offlineDir, "index.json").writeText(indexArr.toString())
            OfflineStore.load(offlineDir)

            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct_bug025b"))
            LibraryHygieneEngine.clockForTest = { now }
            LibraryHygieneEngine.activePlaybackIdsForTest = { emptySet() }

            // Cancel halfway (after 4 of 10 files deleted) AND simulate final index write failure (crash before commit).
            val progressCount = AtomicInteger(0)
            OfflineStore.indexWriterForTest = { _, _ -> throw IOException("simulated process interruption before index commit") }

            val outcome = LibraryHygieneEngine.cleanStaleDownloads(
                context = ctx,
                entries = entries,
                isCancelled = { progressCount.get() >= 4 },
                onProgress = { done, _ -> progressCount.set(done) },
            )
            OfflineStore.indexWriterForTest = null

            // Must NOT report false success when final index write was interrupted.
            assertEquals(0, outcome.committed)
            assertEquals(6, outcome.skipped)
            assertEquals(4, outcome.failed)
            assertTrue("Pending deletes marker should exist for recovery", File(offlineDir, "pending-deletes.json").exists())

            // Reopen store: reconciles the 4 removed files out of index without losing the 6 retained ones.
            OfflineStore.load(offlineDir)
            assertEquals(6, OfflineStore.tracks.size)
            for (i in 0 until 4) {
                assertFalse("Deleted track c_$i must be reconciled out", OfflineStore.tracks.containsKey("c_$i"))
                assertFalse(File(audioDir, "c_$i.ogg").exists())
            }
            for (i in 4 until 10) {
                assertTrue("Retained track c_$i must not be lost", OfflineStore.tracks.containsKey("c_$i"))
                assertTrue("Retained file c_$i.ogg must remain intact", File(audioDir, "c_$i.ogg").exists())
            }
            assertFalse("Pending deletes marker cleaned after reconciliation", File(offlineDir, "pending-deletes.json").exists())
        } finally {
            OfflineStore.indexWriterForTest = null
            LibraryHygieneEngine.clockForTest = null
            LibraryHygieneEngine.activePlaybackIdsForTest = null
            ListenHistory.clear()
            OfflineStore.tracks.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug026B_midScanPermissionRevokeShowsIncompleteWarningAndRegrantRescanRecoversWithoutRestart() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug026b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        var mediaPermGranted = true
        val deviceTracks = listOf(
            LocalTrack(1L, Uri.parse("content://media/external/audio/media/10"), "Song", "Band", "Alb", 200_000L, Uri.EMPTY, folder = "Music/A"),
            LocalTrack(2L, Uri.parse("content://media/external/audio/media/11"), "Song", "Band", "Alb", 200_500L, Uri.EMPTY, folder = "Music/B"),
        )

        try {
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            LibraryHygieneEngine.hasMediaPermissionForTest = { mediaPermGranted }

            // 1. Revoke permission mid-scan -> must report PERMISSION_DENIED incomplete warning, 0 local files.
            LibraryHygieneEngine.localTracksRefreshProviderForTest = { _, _ ->
                mediaPermGranted = false
                deviceTracks
            }
            val revokedReport = LibraryHygieneEngine.scan(ctx, isGuest = true, refresh = true)
            assertEquals(HygieneSourceHealth.PERMISSION_DENIED, revokedReport.scanHealth.localMedia)
            assertTrue(revokedReport.isIncomplete)
            assertFalse(revokedReport.isSpotless)
            assertEquals(0, revokedReport.scannedLocalFiles)
            assertTrue(revokedReport.duplicateLocalFiles.isEmpty())

            // 2. Re-grant permission and rescan without restart -> recovers accurate counts immediately.
            mediaPermGranted = true
            LibraryHygieneEngine.localTracksRefreshProviderForTest = { _, refresh ->
                assertTrue("Explicit rescan must pass refresh=true", refresh)
                deviceTracks
            }
            val recoveredReport = LibraryHygieneEngine.scan(ctx, isGuest = true, refresh = true)
            assertEquals(HygieneSourceHealth.OK, recoveredReport.scanHealth.localMedia)
            assertFalse(recoveredReport.isIncomplete)
            assertEquals(2, recoveredReport.scannedLocalFiles)
            assertEquals(1, recoveredReport.duplicateLocalFiles.size)
        } finally {
            LibraryHygieneEngine.hasMediaPermissionForTest = null
            LibraryHygieneEngine.localTracksRefreshProviderForTest = null
            dir.deleteRecursively()
        }
    }
}
