package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.data.preferences.AudioOutputKind
import com.music.spotui.data.preferences.ConnectedAudioOutput
import com.music.spotui.data.preferences.DeviceEqProfile
import com.music.spotui.data.preferences.EqPreset
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoEqUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rendersConnectedHeadphoneCardAndTriggersSave() {
        var savedClicked = false
        val output = ConnectedAudioOutput("bluetooth:pixel_buds_pro", "Pixel Buds Pro", AudioOutputKind.BLUETOOTH)
        val existing = DeviceEqProfile(
            deviceKey = "wired:studio",
            displayName = "Studio Headphones",
            kind = AudioOutputKind.WIRED,
            enabled = true,
            preset = EqPreset.ACOUSTIC,
            customGains = EqPreset.ACOUSTIC.gains,
            customPreamp = EqPreset.ACOUSTIC.preamp,
            spatial = false,
            spatialWidth = 1.6f,
        )

        rule.setContent {
            MaterialTheme {
                DeviceAutoEqHeroCard(
                    output = output,
                    gains = EqPreset.BASS_BOOST.gains,
                    enabled = true,
                    hasSavedProfile = false,
                    savedProfiles = listOf(existing),
                    onSaveCurrent = { savedClicked = true },
                    onApplyProfile = {},
                    onDeleteProfile = {},
                )
            }
        }

        rule.onNodeWithText("Pixel Buds Pro").assertIsDisplayed()
        rule.onNodeWithText("Studio Headphones").assertIsDisplayed()
        rule.onNodeWithText("Save Curve for This Device").performClick()
        assertTrue(savedClicked)
    }
}
