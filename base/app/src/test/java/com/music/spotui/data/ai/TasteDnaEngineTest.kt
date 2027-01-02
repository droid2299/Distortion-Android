package com.music.spotui.data.ai

import com.music.spotui.data.local.ListenHistory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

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
            featureLookup = { _, _ -> null },
        )
        // Without acoustic analysis, avgBpm MUST be null (never fabricated from listening hours).
        assertNull(profile.avgBpm)

        val code = TasteDnaEngine.encode(profile)
        assertTrue(code.startsWith(TasteDnaEngine.CODE_PREFIX))
        assertTrue(code.length < 400)

        val decoded = TasteDnaEngine.decode(code)
        assertNotNull(decoded)
        assertEquals("Darryl", decoded!!.nickname)
        assertNull(decoded.avgBpm)
        assertEquals(profile.archetype, decoded.archetype)
        assertEquals(profile.topArtists.map { it.name }, decoded.topArtists.map { it.name })
        assertEquals(profile.clockQuadrants, decoded.clockQuadrants)
    }

    @Test
    fun measuredAudioAnalysisPopulatesAndRoundTripsRealAvgBpm() {
        val bpms = mapOf("k0" to 120.0, "k1" to 128.0, "k2" to 124.0)
        val profile = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf("Daft Punk", "Justice", "Air"), hourUtc = 21),
            nickname = "Audio",
            zoneId = ZoneOffset.UTC,
            featureLookup = { key, _ ->
                bpms[key]?.let { AudioProfile(it, 0, -10.0, 0.6f, 0.5f, 0.4f, true) }
            },
        )
        assertEquals(124, profile.avgBpm)
        val decoded = TasteDnaEngine.decode(TasteDnaEngine.encode(profile))
        assertEquals(124, decoded?.avgBpm)
    }

    @Test
    fun identicalProfilesScore100AndDisjointScoreLow() {
        val mine = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf("Daft Punk", "Justice", "Air"), hourUtc = 23),
            nickname = "Me",
            zoneId = ZoneOffset.UTC,
            featureLookup = { _, _ -> null },
        )
        val sameMatch = TasteDnaEngine.compareDna(mine, mine)
        assertEquals(100, sameMatch.scorePercent)
        assertEquals(MatchHeadline.SOULMATES, sameMatch.headlineKey)
        assertEquals(3, sameMatch.sharedArtists.size)

        val different = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf("Taylor Swift", "Kacey Musgraves", "Noah Kahan"), hourUtc = 8),
            nickname = "Alex",
            zoneId = ZoneOffset.UTC,
            featureLookup = { _, _ -> null },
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

    private fun assertNoBrokenSurrogates(s: String) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (Character.isHighSurrogate(ch)) {
                assertTrue("Unpaired high surrogate at index $i", i + 1 < s.length && Character.isLowSurrogate(s[i + 1]))
                i += 2
            } else {
                assertFalse("Unpaired low surrogate at index $i", Character.isLowSurrogate(ch))
                i++
            }
        }
    }

    @Test
    fun tcBug027A_tenMultiByteCjkArtistsStayWithin1400BudgetDecodeCleanlyAndPreserveArtistIdentity() {
        // Exact spec baseline: 10 names each 31 copies of 音 + 1 digit, weight 100, Listener,
        // clock [25, 25, 25, 25], e=50, t=10, archetype Daylight Nomad.
        val cjkArtists = (0..9).map { digit ->
            TasteArtistWeight(name = "音".repeat(31) + digit.toString(), weight = 100)
        }
        val profile = TasteDnaProfile(
            nickname = "Listener",
            topArtists = cjkArtists,
            clockQuadrants = listOf(25, 25, 25, 25),
            explorerScore = 50,
            avgBpm = null,
            totalListens = 10,
            archetype = "Daylight Nomad",
        )

        val export = TasteDnaEngine.encodeDetailed(profile)
        assertTrue(export.code.startsWith(TasteDnaEngine.CODE_PREFIX))
        assertTrue(
            "Exported code length ${export.code.length} must fit <= ${TasteDnaEngine.MAX_CODE_LENGTH}",
            export.code.length <= TasteDnaEngine.MAX_CODE_LENGTH,
        )
        val payload = export.code.removePrefix(TasteDnaEngine.CODE_PREFIX)
        assertTrue("Payload must be unpadded URL-safe Base64", payload.matches(Regex("^[A-Za-z0-9_-]+$")))
        assertTrue("Must disclose reduction when lowest-ranked artists are omitted", export.wasReduced)
        assertTrue("Expected at least 1 lowest-ranked artist omitted", export.omittedArtistCount >= 1)
        assertEquals(10 - export.omittedArtistCount, export.exportedProfile.topArtists.size)

        // Included artist identities must NEVER be truncated; lowest ranks are omitted instead.
        export.exportedProfile.topArtists.forEachIndexed { idx, artist ->
            assertEquals("Artist #$idx must remain intact", cjkArtists[idx].name, artist.name)
            assertNoBrokenSurrogates(artist.name)
        }

        // Round-trip: decode(code) must match exportedProfile preview exactly.
        val decoded = TasteDnaEngine.decode(export.code)
        assertNotNull("Every exported code must decode cleanly", decoded)
        assertEquals("Preview exportedProfile must match decoded payload", export.exportedProfile, decoded)
    }

    @Test
    fun tcBug027B_emojiEscapedQuotesExact1400And1401BoundaryAndLegacyCode() {
        // 1. Emoji + escaped quotes + backslashes: never split surrogate pairs and always decode cleanly.
        val emojiNick = "🎵🔥🎧🎸🎹🥁🎺🎻🎷🪕🪘🎤".repeat(2) // 24 emoji = 48 UTF-16 chars, 96 UTF-8 bytes
        val emojiArch = "✨🌙🎶💫".repeat(8) // 32 emoji = 64 UTF-16 chars, 128 UTF-8 bytes
        val quotedArtists = (1..8).map { i ->
            TasteArtistWeight("""Artist "$i" \ "音音音音音音音音音音音音音音音音音音音音音音音音" 🎵""", 100 - i)
        }
        val emojiProfile = TasteDnaProfile(
            nickname = emojiNick,
            topArtists = quotedArtists,
            clockQuadrants = listOf(10, 20, 30, 40),
            explorerScore = 75,
            avgBpm = 118,
            totalListens = 40,
            archetype = emojiArch,
        )
        val emojiExport = TasteDnaEngine.encodeDetailed(emojiProfile)
        assertTrue(emojiExport.code.length <= TasteDnaEngine.MAX_CODE_LENGTH)
        assertNoBrokenSurrogates(emojiExport.exportedProfile.nickname)
        assertNoBrokenSurrogates(emojiExport.exportedProfile.archetype)
        emojiExport.exportedProfile.topArtists.forEach { assertNoBrokenSurrogates(it.name) }
        val decodedEmoji = TasteDnaEngine.decode(emojiExport.code)
        assertNotNull(decodedEmoji)
        assertEquals(emojiExport.exportedProfile, decodedEmoji)

        // 2. When reducing optional text alone suffices to fit <= 1400, keep ALL artists intact.
        val optionalShrinkArtists = (0..8).map { i ->
            TasteArtistWeight("音".repeat(30) + i.toString(), 100 - i)
        }
        val optionalShrinkProfile = TasteDnaProfile(
            nickname = "🎵".repeat(24),
            topArtists = optionalShrinkArtists,
            clockQuadrants = listOf(25, 25, 25, 25),
            explorerScore = 50,
            avgBpm = null,
            totalListens = 9,
            archetype = "🎧".repeat(32),
        )
        val shrinkExport = TasteDnaEngine.encodeDetailed(optionalShrinkProfile)
        assertTrue(shrinkExport.code.length <= TasteDnaEngine.MAX_CODE_LENGTH)
        assertEquals("Reducing optional text first should preserve all 9 artists", 0, shrinkExport.omittedArtistCount)
        assertTrue(shrinkExport.trimmedArchetype || shrinkExport.trimmedNickname)
        assertNoBrokenSurrogates(shrinkExport.exportedProfile.nickname)
        assertNoBrokenSurrogates(shrinkExport.exportedProfile.archetype)
        assertEquals(shrinkExport.exportedProfile, TasteDnaEngine.decode(shrinkExport.code))

        // 3. Exact 1400 vs 1401 character boundary on decoder.
        // Payload length = 1400 - 8 ("DSTDNA1:") = 1392 Base64 chars = exactly 1044 raw UTF-8 bytes!
        fun makeExactLengthCode(targetTotalLength: Int): String {
            val baseJson = """{"n":"Boundary","a":[["Daft Punk",100]],"c":[25,25,25,25],"e":50,"t":5,"k":"Daylight Nomad","pad":""}"""
            val prefixLen = TasteDnaEngine.CODE_PREFIX.length
            val b64Target = targetTotalLength - prefixLen
            // Base64 unpadded length L = ceil(n * 4 / 3): pick raw byte count n whose unpadded b64 length == b64Target
            val rawBytesTarget = (b64Target * 3) / 4
            val padCount = rawBytesTarget - baseJson.toByteArray(StandardCharsets.UTF_8).size
            val paddedJson = baseJson.replace("\"pad\":\"\"", "\"pad\":\"${"x".repeat(padCount)}\"")
            val b64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(paddedJson.toByteArray(StandardCharsets.UTF_8))
            return "${TasteDnaEngine.CODE_PREFIX}$b64"
        }

        val exact1400 = makeExactLengthCode(1400)
        assertEquals(1400, exact1400.length)
        val decoded1400 = TasteDnaEngine.decode(exact1400)
        assertNotNull("Exact 1400-char valid code must be accepted", decoded1400)
        assertEquals("Boundary", decoded1400!!.nickname)

        val exact1401 = makeExactLengthCode(1402) // 1394 b64 chars (valid b64 length; 1393 mod 4 == 1 is impossible in b64)
        assertTrue(exact1401.length > TasteDnaEngine.MAX_CODE_LENGTH)
        assertNull("Over-limit code (>1400 chars) must be rejected", TasteDnaEngine.decode(exact1401))
        assertNull("1401-char input must be rejected", TasteDnaEngine.decode(exact1400 + "A"))
        // Exact 1401-char input whose inner Base64 payload is valid (1392 chars after prefix+space):
        // directly proves the 1400 vs 1401 length bound cannot be off-by-one.
        val validB64At1401 = TasteDnaEngine.CODE_PREFIX + " " + exact1400.removePrefix(TasteDnaEngine.CODE_PREFIX)
        assertEquals(1401, validB64At1401.length)
        assertNull("Exact 1401-char code with valid inner Base64 must be rejected", TasteDnaEngine.decode(validB64At1401))

        // 4. Malformed UTF-8 bytes inside valid Base64 must be rejected (no U+FFFD replacement).
        val badUtf8 = byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 'n'.code.toByte(), '"'.code.toByte(), ':'.code.toByte(), '"'.code.toByte(), 0xC3.toByte(), 0x28.toByte(), '"'.code.toByte(), '}'.code.toByte())
        val badUtf8Code = TasteDnaEngine.CODE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(badUtf8)
        assertNull("Invalid UTF-8 payload must be rejected", TasteDnaEngine.decode(badUtf8Code))

        // 4b. Trailing whitespace at code-point boundary & lone-surrogate-shielded whitespace must round-trip identically.
        val trailingSpaceProfile = TasteDnaProfile(
            nickname = "Midnight Electronic Mix Set", // index 23 is ' '
            topArtists = listOf(TasteArtistWeight("Daft Punk", 100)),
            clockQuadrants = listOf(25, 25, 25, 25),
            explorerScore = 50,
            avgBpm = null,
            totalListens = 4,
            archetype = "Atmospheric Nocturnal Explorer  Extra", // index 31 is ' '
        )
        val trailingSpaceExport = TasteDnaEngine.encodeDetailed(trailingSpaceProfile)
        assertEquals("Midnight Electronic Mix", trailingSpaceExport.exportedProfile.nickname)
        assertEquals("Atmospheric Nocturnal Explorer", trailingSpaceExport.exportedProfile.archetype)
        assertEquals(
            "exportedProfile must match decode(code) even when cap lands on whitespace",
            trailingSpaceExport.exportedProfile,
            TasteDnaEngine.decode(trailingSpaceExport.code),
        )
        val surrogateShieldedJson = """{"n":"\uD83D hello \uDC00","a":[["Daft Punk",100]],"c":[25,25,25,25],"e":50,"t":3,"k":"\uD83D Night \uDC00"}"""
        val surrogateShieldedCode = TasteDnaEngine.CODE_PREFIX +
            Base64.getUrlEncoder().withoutPadding().encodeToString(surrogateShieldedJson.toByteArray(StandardCharsets.UTF_8))
        val surrogateDecoded = TasteDnaEngine.decode(surrogateShieldedCode)
        assertNotNull(surrogateDecoded)
        assertEquals("hello", surrogateDecoded!!.nickname)
        assertEquals("Night", surrogateDecoded.archetype)

        // 5. Valid legacy DSTDNA1 example must still be accepted.
        val legacyJson = JSONObject()
            .put("n", "LegacyUser")
            .put("a", JSONArray().put(JSONArray().put("Daft Punk").put(100)))
            .put("c", JSONArray(listOf(10, 20, 30, 40)))
            .put("e", 65)
            .put("b", 122)
            .put("t", 18)
            .put("k", "Midnight Explorer")
            .toString()
        val legacyCode = TasteDnaEngine.CODE_PREFIX +
            Base64.getUrlEncoder().withoutPadding().encodeToString(legacyJson.toByteArray(StandardCharsets.UTF_8))
        val legacyDecoded = TasteDnaEngine.decode(legacyCode)
        assertNotNull("Valid legacy code must be accepted", legacyDecoded)
        assertEquals("LegacyUser", legacyDecoded!!.nickname)
        assertEquals(122, legacyDecoded.avgBpm)
        assertEquals(listOf("Daft Punk"), legacyDecoded.topArtists.map { it.name })
    }

    @Test
    fun tcBug027_computeDnaAndCompareNeverSilentlyTruncateArtistIdentity() {
        val artistA = "The Very Long Experimental Collective — Studio Alpha"
        val artistB = "The Very Long Experimental Collective — Studio Beta"
        assertEquals(artistA.take(32), artistB.take(32))

        val mine = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf(artistA, artistA), hourUtc = 20),
            nickname = "Me",
            zoneId = ZoneOffset.UTC,
            featureLookup = { _, _ -> null },
        )
        val friend = TasteDnaEngine.computeDna(
            listens = sampleListens(listOf(artistB, artistB), hourUtc = 20),
            nickname = "Friend",
            zoneId = ZoneOffset.UTC,
            featureLookup = { _, _ -> null },
        )

        assertEquals(listOf(artistA), mine.topArtists.map { it.name })
        assertEquals(listOf(artistB), friend.topArtists.map { it.name })

        val match = TasteDnaEngine.compareDna(mine, friend)
        assertEquals("Distinct >32-char artists sharing a 32-char prefix must not collide as shared", emptyList<String>(), match.sharedArtists)
        assertEquals(0, match.artistOverlapPercent)
        assertEquals(listOf(artistB), match.discoveriesFromFriend)
    }

    @Test
    fun tcBug028A_loadForSessionLoadsOnceOnIoAggregatesOnDefaultAndWithNicknameCopiesWithoutReload() = runBlocking {
        TasteDnaEngine.clearSessionCache()
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "dna-io-test") }
        val compExec = Executors.newSingleThreadExecutor { r -> Thread(r, "dna-compute-test") }
        val ioDisp = ioExec.asCoroutineDispatcher()
        val compDisp = compExec.asCoroutineDispatcher()
        try {
            val base = Instant.parse("2026-12-10T20:00:00Z").toEpochMilli()
            val tenThousand = List(10_000) { idx ->
                val artist = "Artist ${idx % 25}"
                ListenHistory.Listen(
                    atMs = base + idx * 1_000L,
                    key = "k${idx % 200}",
                    title = "Track ${idx % 200}",
                    artist = artist,
                    album = "Album",
                    cover = "",
                    playedMs = 180_000L,
                    source = ListenHistory.Source.LOCAL,
                    artists = listOf(artist),
                )
            }
            val historyLoads = AtomicInteger(0)
            var historyThread = ""
            var lookupThread = ""
            val key = TasteDnaLoadKey(
                sessionKey = TasteDnaSessionKey(isGuest = true, ownerKey = "guest", sessionGeneration = 1L),
                historyRevision = 7L,
            )

            val first = TasteDnaEngine.loadForSession(
                key = key,
                zoneId = ZoneOffset.UTC,
                ioDispatcher = ioDisp,
                computeDispatcher = compDisp,
                historyLoader = {
                    historyThread = Thread.currentThread().name
                    historyLoads.incrementAndGet()
                    tenThousand
                },
                featureLookup = { _, _ ->
                    if (lookupThread.isEmpty()) lookupThread = Thread.currentThread().name
                    null
                },
            )
            assertTrue("History must be read on IO dispatcher, got $historyThread", historyThread.startsWith("dna-io-test"))
            assertTrue("Aggregation must run on Default/compute dispatcher, got $lookupThread", lookupThread.startsWith("dna-compute-test"))
            assertEquals(1, historyLoads.get())
            assertEquals(10_000, first.totalListens)

            // Re-requesting the same (sessionKey, historyRevision) — e.g. rotation — hits cache with 0 extra loads.
            val cached = TasteDnaEngine.loadForSession(
                key = key,
                zoneId = ZoneOffset.UTC,
                ioDispatcher = ioDisp,
                computeDispatcher = compDisp,
                historyLoader = {
                    historyLoads.incrementAndGet()
                    tenThousand
                },
                featureLookup = { _, _ -> null },
            )
            assertEquals(1, historyLoads.get())
            assertEquals(first, cached)

            // Typing 20 characters only copies nickname — zero history reloads, zero re-aggregation.
            var current = cached
            val typed = StringBuilder()
            for (i in 1..20) {
                typed.append(('a' + (i - 1) % 26))
                current = TasteDnaEngine.withNickname(current, typed.toString(), isGuest = true)
            }
            assertEquals(1, historyLoads.get())
            assertEquals(typed.toString(), current.nickname)
            assertEquals(first.topArtists, current.topArtists)
            assertEquals(first.clockQuadrants, current.clockQuadrants)
            assertEquals(10_000, current.totalListens)

            // Advancing historyRevision triggers exactly one fresh load.
            val nextRevKey = key.copy(historyRevision = 8L)
            TasteDnaEngine.loadForSession(
                key = nextRevKey,
                zoneId = ZoneOffset.UTC,
                ioDispatcher = ioDisp,
                computeDispatcher = compDisp,
                historyLoader = {
                    historyLoads.incrementAndGet()
                    tenThousand.take(5)
                },
                featureLookup = { _, _ -> null },
            )
            assertEquals(2, historyLoads.get())
        } finally {
            TasteDnaEngine.clearSessionCache()
            ioExec.shutdownNow()
            compExec.shutdownNow()
        }
    }

    @Test
    fun tcBug028B_clearSessionCachePreventsInFlightRetiredSessionFromRepopulatingCache() = runBlocking {
        TasteDnaEngine.clearSessionCache()
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "dna-io-b") }
        val compExec = Executors.newSingleThreadExecutor { r -> Thread(r, "dna-comp-b") }
        try {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val keyA = TasteDnaLoadKey(
                sessionKey = TasteDnaSessionKey(isGuest = false, ownerKey = "acctA", sessionGeneration = 1L),
                historyRevision = 1L,
            )
            val jobA = async {
                TasteDnaEngine.loadForSession(
                    key = keyA,
                    zoneId = ZoneOffset.UTC,
                    ioDispatcher = ioExec.asCoroutineDispatcher(),
                    computeDispatcher = compExec.asCoroutineDispatcher(),
                    historyLoader = {
                        entered.complete(Unit)
                        release.await()
                        sampleListens(listOf("Daft Punk"), hourUtc = 21)
                    },
                    featureLookup = { _, _ -> null },
                )
            }
            entered.await()
            // Session switches while loadA is in flight -> clearSessionCache bumps cacheEpoch.
            TasteDnaEngine.clearSessionCache()
            release.complete(Unit)
            jobA.await()
            yield()

            assertNull(
                "Retired session load finishing after clearSessionCache must not repopulate cache",
                TasteDnaEngine.cachedFor(keyA),
            )
        } finally {
            TasteDnaEngine.clearSessionCache()
            ioExec.shutdownNow()
            compExec.shutdownNow()
        }
    }
}
