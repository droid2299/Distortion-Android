package com.music.spotui.data.ai

import kotlin.math.abs

/**
 * Generates human-friendly titles, subtitles, and insight commentary completely on-device.
 * Default implementation ([LocalInsightCopyEngine]) is deterministic, 0 MB, and works on every phone.
 */
interface OnDeviceCopyEngine {
    fun daylistTitle(slot: DaySlot, isWeekend: Boolean, moodLabel: String?, topArtist: String?): String
    fun daylistSubtitle(slot: DaySlot, topArtists: List<String>, avgBpm: Int?): String
    fun dailyMixSubtitle(topArtists: List<String>): String
    fun mixReasonSummary(
        isDaylist: Boolean,
        slot: DaySlot,
        listenCount: Int,
        avgBpm: Int?,
        moodLabel: String?,
    ): String
}

object LocalInsightCopyEngine : OnDeviceCopyEngine {
    private val morningMoods = listOf("Fresh", "Sunlit", "Bright", "Easygoing")
    private val afternoonMoods = listOf("Momentum", "Focused", "Cruising", "Midday")
    private val eveningMoods = listOf("Golden Hour", "Unwind", "After-Work", "Warm")
    private val lateNightMoods = listOf("Midnight", "After-Hours", "Velvet", "Nocturnal")

    override fun daylistTitle(slot: DaySlot, isWeekend: Boolean, moodLabel: String?, topArtist: String?): String {
        val seed = abs((topArtist.orEmpty().hashCode() * 31) + slot.ordinal + if (isWeekend) 7 else 0)
        val slotLabel = when (slot) {
            DaySlot.MORNING -> if (isWeekend) "Weekend Morning" else "Morning"
            DaySlot.AFTERNOON -> if (isWeekend) "Weekend Afternoon" else "Afternoon"
            DaySlot.EVENING -> if (isWeekend) "Weekend Evening" else "Evening"
            DaySlot.LATE_NIGHT -> "Late-Night"
        }
        val descriptor = moodLabel ?: when (slot) {
            DaySlot.MORNING -> morningMoods[seed % morningMoods.size]
            DaySlot.AFTERNOON -> afternoonMoods[seed % afternoonMoods.size]
            DaySlot.EVENING -> eveningMoods[seed % eveningMoods.size]
            DaySlot.LATE_NIGHT -> lateNightMoods[seed % lateNightMoods.size]
        }
        return "$descriptor $slotLabel Mix"
    }

    override fun daylistSubtitle(slot: DaySlot, topArtists: List<String>, avgBpm: Int?): String {
        val artists = formatArtists(topArtists)
        val tempo = avgBpm?.let { " · ~$it BPM" }.orEmpty()
        return if (artists.isNotBlank()) "$artists$tempo" else "Tailored to your ${slot.displayName.lowercase()} listening$tempo"
    }

    override fun dailyMixSubtitle(topArtists: List<String>): String =
        formatArtists(topArtists).ifBlank { "Personalized on this device" }

    override fun mixReasonSummary(
        isDaylist: Boolean,
        slot: DaySlot,
        listenCount: Int,
        avgBpm: Int?,
        moodLabel: String?,
    ): String {
        val parts = mutableListOf<String>()
        if (isDaylist) {
            parts += "Built on-device from your ${slot.displayName.lowercase()} habits ($listenCount plays)"
        } else {
            parts += "Clustered on-device from $listenCount plays on this phone"
        }
        if (!moodLabel.isNullOrBlank()) parts += "$moodLabel vibe"
        if (avgBpm != null) parts += "Avg $avgBpm BPM"
        parts += "100% private"
        return parts.joinToString(" · ")
    }

    private fun formatArtists(artists: List<String>): String {
        val clean = artists.filter { it.isNotBlank() }.distinct()
        return when (clean.size) {
            0 -> ""
            1 -> clean[0]
            2 -> "${clean[0]} and ${clean[1]}"
            else -> "${clean[0]}, ${clean[1]}, ${clean[2]} and more"
        }
    }
}
