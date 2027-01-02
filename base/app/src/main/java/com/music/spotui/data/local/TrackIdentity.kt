package com.music.spotui.data.local

import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.extensions.ExtensionAudio

/**
 * Single source of truth for local, playlist, and history track identity normalization and
 * resolution (BUG-012).
 *
 * Invariants:
 * 1. Playlist rows retain their per-occurrence UUID ([LocalItem.key]) so intentional repeats
 *    remain distinct and individually selectable in playlists and queues.
 * 2. Listening history additively persists [ListenHistory.Listen.mediaUri] and optional
 *    [ListenHistory.Listen.mediaStoreId] without breaking legacy JSONL lines.
 * 3. Legacy `local:<hash>` listens resolve ONLY with unique playlist/MediaStore proof; hash
 *    collisions across distinct recordings are treated as ambiguous and resolve to `null`.
 * 4. Track identity is NEVER inferred by title or title+artist alone.
 * 5. Shared device `content://` tracks require active audio read permission; when permission
 *    disappears, no unrelated file is selected and unavailable state (`null`) is retained.
 */
object TrackIdentity {
    private val MEDIASTORE_AUDIO_REGEX = Regex(
        """^content://media/([^/]+)/audio/media/(\d+)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val EXT_TRACK_REGEX = Regex(
        """^myspoti-ext://track/([^/?#]+)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )

    /** Legacy occurrence-to-track numeric hash used by [LocalItem.toTrack]. */
    fun occurrenceHashOf(occurrenceKey: String): Long =
        occurrenceKey.hashCode().toLong() and 0x7fffffffL

    /** Extracts a non-negative MediaStore `_ID` from a `content://media/.../audio/media/<id>` URI. */
    fun mediaStoreIdFromUri(rawUri: String?): Long? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val match = MEDIASTORE_AUDIO_REGEX.matchEntire(trimmed) ?: return null
        return match.groupValues[2].toLongOrNull()?.takeIf { it >= 0L }
    }

    /** Extracts a Spotify track ID from `spotify:track:<id>` or `myspoti-ext://track/<id>`. */
    fun spotifyIdFromUri(rawUri: String?): String {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("spotify:track:")) {
            return trimmed.removePrefix("spotify:track:").substringBefore('|').substringBefore('?').trim()
        }
        val ext = EXT_TRACK_REGEX.matchEntire(trimmed)
        if (ext != null) return ext.groupValues[1].trim()
        return ""
    }

    /** Normalizes a media URI string (`content://...`, `file://...`, etc.); returns `""` for non-URIs. */
    fun normalizeMediaUri(rawUri: String?): String {
        var s = rawUri?.trim().orEmpty()
        if (s.isEmpty()) return ""
        if (s.startsWith("local:") && s.contains("://")) {
            s = s.removePrefix("local:").trim()
        }
        if (!s.contains("://")) return ""
        val msId = mediaStoreIdFromUri(s)
        if (msId != null) {
            val volume = MEDIASTORE_AUDIO_REGEX.matchEntire(s)!!.groupValues[1].lowercase()
            val canonicalVolume = if (volume == "external_primary") "external" else volume
            return "content://media/$canonicalVolume/audio/media/$msId"
        }
        return s
    }

    /** True when [rawUri] points to shared Android content storage requiring audio read permission. */
    // Keep existing primary keys. A removable or internal volume needs the full URI.
    private fun scopedMedia(uri: String) =
        mediaStoreIdFromUri(uri) != null && !uri.startsWith("content://media/external/")

    fun requiresAudioPermission(rawUri: String?): Boolean {
        val norm = normalizeMediaUri(rawUri)
        return norm.startsWith("content://", ignoreCase = true)
    }

    /** Canonical recording URI for a [LocalTrack] (empty for extension streams which are Spotify tracks). */
    fun mediaUriOf(track: LocalTrack): String {
        val raw = runCatching { track.uri.toString() }.getOrDefault("").trim()
        if (raw.isEmpty() || raw.startsWith("${ExtensionAudio.SCHEME}://", ignoreCase = true)) return ""
        return normalizeMediaUri(raw).ifBlank { raw }
    }

    /** Canonical MediaStore `_ID` for a [LocalTrack], never returning a synthetic UUID occurrence hash. */
    fun mediaStoreIdOf(track: LocalTrack): Long? {
        track.mediaStoreId?.takeIf { it >= 0L }?.let { return it }
        return mediaStoreIdFromUri(runCatching { track.uri.toString() }.getOrDefault(""))
    }

    /** Canonical recording key for a URI string, or null if not a recognizable media/Spotify URI. */
    fun canonicalKeyFromUri(rawUri: String?): String? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val norm = normalizeMediaUri(trimmed)
        val sp = spotifyIdFromUri(trimmed).ifBlank { spotifyIdFromUri(norm) }
        if (sp.isNotBlank()) return "spotify:track:$sp"
        if (scopedMedia(norm)) return "local:uri:$norm"
        val msId = mediaStoreIdFromUri(norm) ?: mediaStoreIdFromUri(trimmed)
        if (msId != null) return "local:ms:$msId"
        if (norm.isNotEmpty()) return "local:uri:$norm"
        return null
    }

    /** Canonical recording key for a [LocalTrack]. */
    fun canonicalKeyOf(track: LocalTrack): String {
        val rawUri = runCatching { track.uri.toString() }.getOrDefault("")
        val sp = spotifyIdFromUri(rawUri)
        if (sp.isNotBlank()) return "spotify:track:$sp"
        val norm = normalizeMediaUri(rawUri)
        if (scopedMedia(norm)) return "local:uri:$norm"
        val msId = mediaStoreIdOf(track)
        if (msId != null) return "local:ms:$msId"
        if (norm.isNotEmpty()) return "local:uri:$norm"
        return "local:${track.id}"
    }

    /** Result of proving a legacy numeric `local:<hash>` listen ID against playlists and local tracks. */
    sealed interface LegacyProof {
        data class Unique(val canonicalKey: String, val mediaUri: String, val mediaStoreId: Long?) : LegacyProof
        data object Ambiguous : LegacyProof
        data object Unresolved : LegacyProof
    }

    /**
     * Immutable resolution context built from currently accessible [LocalTrack]s and stored
     * [LocalItem] playlist occurrences. Enforces [hasAudioPermission] for `content://` tracks and
     * detects legacy occurrence hash collisions across distinct recordings.
     */
    class ResolutionContext(
        localTracks: List<LocalTrack> = emptyList(),
        playlistItems: List<LocalItem> = emptyList(),
        val hasAudioPermission: Boolean = true,
    ) {
        val accessibleByMediaStoreId: Map<Long, LocalTrack>
        val accessibleByUri: Map<String, LocalTrack>
        val accessibleByTrackId: Map<Long, LocalTrack>
        val accessibleBySpotifyId: Map<String, LocalTrack>
        private val ambiguousIds = HashSet<Long>()
        private val playlistProofsByHash: Map<Long, LegacyProof>

        init {
            val byMs = LinkedHashMap<Long, LocalTrack>()
            val byUri = LinkedHashMap<String, LocalTrack>()
            val byId = LinkedHashMap<Long, LocalTrack>()
            val bySp = LinkedHashMap<String, LocalTrack>()

            for (track in localTracks) {
                val rawUri = runCatching { track.uri.toString() }.getOrDefault("")
                if (!hasAudioPermission && requiresAudioPermission(rawUri)) continue
                val msId = mediaStoreIdOf(track)
                val normUri = mediaUriOf(track)
                val sp = spotifyIdFromUri(rawUri)
                if (msId != null) {
                    val previous = byMs.putIfAbsent(msId, track)
                    if (previous != null && mediaUriOf(previous) != normUri) ambiguousIds.add(msId)
                }
                if (normUri.isNotEmpty()) byUri.putIfAbsent(normUri, track)
                if (sp.isNotBlank()) bySp.putIfAbsent(sp, track)
                if (track.occurrenceKey.isBlank()) {
                    byId.putIfAbsent(track.id, track)
                }
            }

            for (id in ambiguousIds) {
                byMs.remove(id)
                byId.remove(id)
            }
            accessibleByMediaStoreId = byMs
            accessibleByUri = byUri
            accessibleByTrackId = byId
            accessibleBySpotifyId = bySp

            val groupedByHash = LinkedHashMap<Long, MutableList<LocalItem>>()
            for (item in playlistItems) {
                if (item.key.isBlank() || item.uri.isBlank()) continue
                val h = occurrenceHashOf(item.key)
                groupedByHash.getOrPut(h) { mutableListOf() }.add(item)
            }

            val proofs = LinkedHashMap<Long, LegacyProof>(groupedByHash.size)
            for ((hash, items) in groupedByHash) {
                proofs[hash] = buildLegacyProof(hash, items, byId, byMs)
            }
            playlistProofsByHash = proofs
        }

        private fun buildLegacyProof(
            hash: Long,
            items: List<LocalItem>,
            byId: Map<Long, LocalTrack>,
            byMs: Map<Long, LocalTrack>,
        ): LegacyProof {
            val distinctCanonicals = LinkedHashSet<String>()
            var chosenUri = ""
            var chosenMsId: Long? = null

            for (item in items) {
                val canonical = canonicalKeyFromUri(item.uri) ?: continue
                distinctCanonicals.add(canonical)
                if (chosenUri.isEmpty()) {
                    chosenUri = normalizeMediaUri(item.uri)
                    chosenMsId = mediaStoreIdFromUri(item.uri)
                }
            }

            // Include any accessible non-playlist track that happens to share this numeric ID so
            // an accidental collision between a playlist occurrence hash and an unrelated MediaStore
            // ID is caught as Ambiguous instead of silently selecting the wrong recording.
            val directTrack = byMs[hash] ?: byId[hash]
            if (directTrack != null) {
                distinctCanonicals.add(canonicalKeyOf(directTrack))
                if (chosenUri.isEmpty()) {
                    chosenUri = mediaUriOf(directTrack)
                    chosenMsId = mediaStoreIdOf(directTrack)
                }
            }

            return when (distinctCanonicals.size) {
                0 -> LegacyProof.Unresolved
                1 -> LegacyProof.Unique(distinctCanonicals.first(), chosenUri, chosenMsId)
                else -> LegacyProof.Ambiguous
            }
        }

        fun proveLegacyHash(legacyId: Long): LegacyProof {
            if (legacyId in ambiguousIds) return LegacyProof.Ambiguous
            playlistProofsByHash[legacyId]?.let { return it }
            val direct = accessibleByMediaStoreId[legacyId] ?: accessibleByTrackId[legacyId]
            if (direct != null) {
                return LegacyProof.Unique(
                    canonicalKey = canonicalKeyOf(direct),
                    mediaUri = mediaUriOf(direct),
                    mediaStoreId = mediaStoreIdOf(direct),
                )
            }
            return LegacyProof.Unresolved
        }

        companion object {
            val EMPTY = ResolutionContext()
        }
    }

    /** Normalized recording identity derived from a [ListenHistory.Listen] and [ctx]. */
    data class NormalizedListenIdentity(
        val canonicalKey: String,
        val spotifyTrackId: String,
        val mediaUri: String,
        val mediaStoreId: Long?,
        val ambiguousLegacyHash: Boolean = false,
    )

    /**
     * Normalizes [listen] into a canonical recording identity without ever inferring by title alone.
     */
    fun normalizeListen(
        listen: ListenHistory.Listen,
        ctx: ResolutionContext = ResolutionContext.EMPTY,
    ): NormalizedListenIdentity {
        val sp = listen.spotifyId().ifBlank {
            spotifyIdFromUri(listen.mediaUri).ifBlank { spotifyIdFromUri(listen.key) }
        }
        if (sp.isNotBlank()) {
            return NormalizedListenIdentity(
                canonicalKey = "spotify:track:$sp",
                spotifyTrackId = sp,
                mediaUri = normalizeMediaUri(listen.mediaUri),
                mediaStoreId = listen.mediaStoreId?.takeIf { it >= 0L } ?: mediaStoreIdFromUri(listen.mediaUri),
            )
        }

        val explicitUri = normalizeMediaUri(listen.mediaUri).ifBlank {
            if (listen.key.contains("://")) normalizeMediaUri(listen.key.removePrefix("local:uri:")) else ""
        }
        if (scopedMedia(explicitUri)) {
            return NormalizedListenIdentity("local:uri:$explicitUri", "", explicitUri, mediaStoreIdFromUri(explicitUri))
        }
        val explicitMsId = listen.mediaStoreId?.takeIf { it >= 0L }
            ?: mediaStoreIdFromUri(explicitUri)
            ?: mediaStoreIdFromUri(listen.mediaUri)
            ?: mediaStoreIdFromUri(listen.key)
        if (explicitMsId != null) {
            return NormalizedListenIdentity(
                canonicalKey = "local:ms:$explicitMsId",
                spotifyTrackId = "",
                mediaUri = explicitUri,
                mediaStoreId = explicitMsId,
            )
        }
        if (explicitUri.isNotEmpty()) {
            return NormalizedListenIdentity(
                canonicalKey = "local:uri:$explicitUri",
                spotifyTrackId = "",
                mediaUri = explicitUri,
                mediaStoreId = null,
            )
        }

        val rawKey = listen.key.trim()
        if (rawKey.startsWith("local:ms:")) {
            val msId = rawKey.removePrefix("local:ms:").toLongOrNull()?.takeIf { it >= 0L }
            if (msId != null) {
                return NormalizedListenIdentity(
                    canonicalKey = "local:ms:$msId",
                    spotifyTrackId = "",
                    mediaUri = "",
                    mediaStoreId = msId,
                )
            }
        }
        if (rawKey.startsWith("local:uri:")) {
            val uri = normalizeMediaUri(rawKey.removePrefix("local:uri:"))
            if (uri.isNotEmpty()) {
                val msId = mediaStoreIdFromUri(uri)
                return NormalizedListenIdentity(
                    canonicalKey = msId?.let { "local:ms:$it" } ?: "local:uri:$uri",
                    spotifyTrackId = "",
                    mediaUri = uri,
                    mediaStoreId = msId,
                )
            }
        }
        if (rawKey.startsWith("local:")) {
            val numericId = rawKey.removePrefix("local:").toLongOrNull()
            if (numericId != null) {
                return when (val proof = ctx.proveLegacyHash(numericId)) {
                    is LegacyProof.Unique -> NormalizedListenIdentity(
                        canonicalKey = proof.canonicalKey,
                        spotifyTrackId = spotifyIdFromUri(proof.canonicalKey),
                        mediaUri = proof.mediaUri,
                        mediaStoreId = proof.mediaStoreId,
                    )
                    LegacyProof.Ambiguous -> NormalizedListenIdentity(
                        canonicalKey = rawKey,
                        spotifyTrackId = "",
                        mediaUri = "",
                        mediaStoreId = null,
                        ambiguousLegacyHash = true,
                    )
                    LegacyProof.Unresolved -> NormalizedListenIdentity(
                        canonicalKey = rawKey,
                        spotifyTrackId = "",
                        mediaUri = "",
                        mediaStoreId = null,
                    )
                }
            }
        }

        // Preserve non-blank opaque keys (including synthetic test keys); never infer by title alone.
        val fallbackKey = rawKey.ifBlank { "unresolved:${listen.atMs}" }
        return NormalizedListenIdentity(
            canonicalKey = fallbackKey,
            spotifyTrackId = "",
            mediaUri = "",
            mediaStoreId = null,
        )
    }

    /** Convenience helper returning the canonical recording key for [listen]. */
    fun canonicalRecordingKey(
        listen: ListenHistory.Listen,
        ctx: ResolutionContext = ResolutionContext.EMPTY,
    ): String = normalizeListen(listen, ctx).canonicalKey

    /**
     * Resolves an accessible [LocalTrack] for a history/mix/Wrapped/AI-DJ item using strict
     * identity proofs (explicit MediaStore ID / URI, canonical key, or unique legacy playlist proof).
     *
     * Returns `null` (unavailable) whenever permission is missing for a `content://` recording,
     * whenever a legacy occurrence hash collides across recordings, or whenever no exact match
     * exists. Never selects an unrelated file or guesses by title alone.
     */
    fun resolveLocalTrack(
        key: String,
        mediaUri: String = "",
        mediaStoreId: Long? = null,
        spotifyTrackId: String = "",
        cachedLocalTrack: LocalTrack? = null,
        ctx: ResolutionContext,
        offlineBySpotifyId: (String) -> LocalTrack? = { sp ->
            runCatching {
                OfflineStore.list().firstOrNull { it.trackId == sp }?.let { OfflineStore.toLocalTrack(it) }
            }.getOrNull()
        },
    ): LocalTrack? {
        // A supplied volume takes precedence over a bare numeric ID, even if the card was ejected.
        val exact = normalizeMediaUri(mediaUri).ifBlank {
            normalizeMediaUri(key.removePrefix("local:uri:"))
        }
        val keyUri = normalizeMediaUri(key.removePrefix("local:uri:"))
        if (mediaStoreIdFromUri(keyUri) != null && keyUri != exact) return null
        val uriId = mediaStoreIdFromUri(exact)
        if (uriId != null) {
            if (!ctx.hasAudioPermission || (mediaStoreId != null && mediaStoreId != uriId)) return null
            return ctx.accessibleByUri[exact]
        }
        // 1. Explicit MediaStore ID (strictly requires audio permission).
        val explicitMsId = mediaStoreId?.takeIf { it >= 0L }
            ?: mediaStoreIdFromUri(mediaUri)
            ?: key.takeIf { it.startsWith("local:ms:") }?.removePrefix("local:ms:")?.toLongOrNull()?.takeIf { it >= 0L }
        if (explicitMsId != null) {
            if (!ctx.hasAudioPermission) return null
            ctx.accessibleByMediaStoreId[explicitMsId]?.let { return it }
            return null
        }

        // 2. Explicit media URI or canonical URI key.
        val explicitUri = normalizeMediaUri(mediaUri).ifBlank {
            when {
                key.startsWith("local:uri:") -> normalizeMediaUri(key.removePrefix("local:uri:"))
                key.contains("://") -> normalizeMediaUri(key)
                else -> ""
            }
        }
        if (explicitUri.isNotEmpty()) {
            if (!ctx.hasAudioPermission && requiresAudioPermission(explicitUri)) return null
            mediaStoreIdFromUri(explicitUri)?.let { msId ->
                return ctx.accessibleByMediaStoreId[msId]
            }
            ctx.accessibleByUri[explicitUri]?.let { return it }
            // Check offline store only if spotifyTrackId is also present and file URI wasn't found.
            val spFromUri = spotifyIdFromUri(explicitUri).ifBlank { spotifyTrackId.trim() }
            if (spFromUri.isNotBlank()) {
                return ctx.accessibleBySpotifyId[spFromUri] ?: offlineBySpotifyId(spFromUri)
            }
            return null
        }

        // 3. Legacy numeric `local:<id>` key — resolve ONLY via unique proof (never collide).
        val trimmedKey = key.trim()
        if (trimmedKey.startsWith("local:")) {
            val numericId = trimmedKey.removePrefix("local:").toLongOrNull()
            if (numericId != null) {
                return when (val proof = ctx.proveLegacyHash(numericId)) {
                    LegacyProof.Ambiguous -> null
                    LegacyProof.Unresolved -> {
                        val sp = spotifyTrackId.trim()
                        if (sp.isNotBlank()) ctx.accessibleBySpotifyId[sp] ?: offlineBySpotifyId(sp) else null
                    }
                    is LegacyProof.Unique -> {
                        if (!ctx.hasAudioPermission && requiresAudioPermission(proof.mediaUri)) return null
                        if (mediaStoreIdFromUri(proof.mediaUri) != null) return ctx.accessibleByUri[proof.mediaUri]
                        proof.mediaStoreId?.let { ctx.accessibleByMediaStoreId[it] }
                            ?: proof.mediaUri.takeIf { it.isNotEmpty() }?.let { ctx.accessibleByUri[it] }
                            ?: ctx.accessibleByTrackId[numericId]
                    }
                }
            }
        }

        // 4. Cached localTrack (still guarded by audio permission for content:// URIs).
        if (cachedLocalTrack != null) {
            val cachedUri = runCatching { cachedLocalTrack.uri.toString() }.getOrDefault("")
            if (!ctx.hasAudioPermission && requiresAudioPermission(cachedUri)) return null
            val cachedMedia = mediaUriOf(cachedLocalTrack)
            if (mediaStoreIdFromUri(cachedMedia) != null) return ctx.accessibleByUri[cachedMedia]
            val cachedMsId = mediaStoreIdOf(cachedLocalTrack)
            if (cachedMsId != null) {
                return ctx.accessibleByMediaStoreId[cachedMsId]
            }
            val normCached = mediaUriOf(cachedLocalTrack)
            if (normCached.isNotEmpty()) {
                ctx.accessibleByUri[normCached]?.let { return it }
            }
            if (!requiresAudioPermission(cachedUri)) return cachedLocalTrack
            return null
        }

        // 5. Spotify download fallback when spotifyTrackId is known.
        val sp = spotifyTrackId.trim().ifBlank { spotifyIdFromUri(trimmedKey) }
        if (sp.isNotBlank()) {
            return ctx.accessibleBySpotifyId[sp] ?: offlineBySpotifyId(sp)
        }

        return null
    }
}
