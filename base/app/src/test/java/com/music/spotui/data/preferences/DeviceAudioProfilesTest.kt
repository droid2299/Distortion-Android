package com.music.spotui.data.preferences

import android.media.AudioDeviceInfo
import com.music.spotui.di.EqBands
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAudioProfilesTest {

    @Test
    fun choosesMediaRouteBeforeOtherConnectedDevices() {
        assertEquals(listOf("speaker"), DeviceAudioProfiles.preferRouted(listOf("speaker"), listOf("bluetooth", "speaker")))
        assertEquals(listOf("bluetooth"), DeviceAudioProfiles.preferRouted(emptyList(), listOf("bluetooth")))
    }

    @Test
    fun unsavedDeviceStartsWithoutPreviousDevicesEffects() {
        val output = ConnectedAudioOutput("speaker", "Speaker", AudioOutputKind.SPEAKER)
        val profile = DeviceAudioProfiles.neutralProfile(output)
        assertEquals(false, profile.enabled)
        assertEquals(false, profile.spatial)
        assertEquals(EqPreset.FLAT, profile.preset)
        assertArrayEquals(FloatArray(EqBands.COUNT), profile.customGains, 0f)
    }

    @Test
    fun normalizesDeviceKeysConsistently() {
        assertEquals(
            "bluetooth:pixel_buds_pro_2",
            DeviceAudioProfiles.normalizeDeviceKey(AudioOutputKind.BLUETOOTH, "Pixel Buds Pro 2"),
        )
        assertEquals(
            "usb:fiio_ka11",
            DeviceAudioProfiles.normalizeDeviceKey(AudioOutputKind.USB, "  FiiO KA11! "),
        )
        assertEquals(
            AudioOutputKind.BLUETOOTH,
            DeviceAudioProfiles.classifyDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
        )
        assertEquals(
            AudioOutputKind.WIRED,
            DeviceAudioProfiles.classifyDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
        )
    }

    @Test
    fun encodesAndDecodesProfilesRoundTrip() {
        val gains = floatArrayOf(3f, 2f, 1f, 0f, -1f, 0f, 1f, 2f, 3f, 2f)
        val profile = DeviceEqProfile(
            deviceKey = "bluetooth:wh_1000xm5",
            displayName = "WH-1000XM5",
            kind = AudioOutputKind.BLUETOOTH,
            enabled = true,
            preset = EqPreset.CUSTOM,
            customGains = gains,
            customPreamp = -2.5f,
            spatial = true,
            spatialWidth = 1.8f,
        )
        val json = DeviceAudioProfiles.encodeProfiles(mapOf(profile.deviceKey to profile))
        val decoded = DeviceAudioProfiles.decodeProfiles(json)
        val restored = decoded[profile.deviceKey]!!

        assertEquals(profile.displayName, restored.displayName)
        assertEquals(profile.kind, restored.kind)
        assertEquals(profile.preset, restored.preset)
        assertEquals(profile.customPreamp, restored.customPreamp, 0.01f)
        assertEquals(profile.spatial, restored.spatial)
        assertEquals(profile.spatialWidth, restored.spatialWidth, 0.01f)
        assertArrayEquals(gains, restored.customGains, 0.01f)
    }

    @Test
    fun adaptiveEqStaysWithinStrictBoundsForSpeech() {
        val offset = AdaptiveEqEngine.computeOffset(analysis = null, isSpeech = true)
        assertEquals(EqBands.COUNT, offset.size)
        offset.forEach { db ->
            assertTrue("Offset $db out of bounds", db in -AdaptiveEqEngine.MAX_OFFSET_DB..AdaptiveEqEngine.MAX_OFFSET_DB)
        }
        // Speech mode cuts low rumble and boosts vocal presence bands.
        assertTrue(offset[0] < 0f)
        assertTrue(offset[5] > 1.5f)
    }
}
