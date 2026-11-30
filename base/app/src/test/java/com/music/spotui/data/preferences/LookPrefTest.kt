package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class LookPrefTest {
    @Test
    fun legacyClassicPreferenceMapsToImmersive() {
        assertEquals(Look.IMMERSIVE, Look.of(null))
        assertEquals(Look.IMMERSIVE, Look.of(""))
        assertEquals(Look.IMMERSIVE, Look.of("CLASSIC"))
        assertEquals(Look.IMMERSIVE, Look.of("IMMERSIVE"))
        assertEquals(Look.IMMERSIVE, Look.of("UNKNOWN"))
    }
}
