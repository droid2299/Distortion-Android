package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.data.catalogue.CatalogueDetails
import com.music.spotui.data.catalogue.CatalogueEntry
import com.music.spotui.data.catalogue.CatalogueKind
import com.music.spotui.data.catalogue.CatalogueSection
import com.music.spotui.data.catalogue.CatalogueSectionKind
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi", application = Application::class)
class GuestDetailImmersiveTest {
    @get:Rule val rule = createComposeRule()

    @Test fun guestArtistDetailRendersImmersiveHeaderActionsAndSections() {
        var played = 0
        var toggledSave = 0
        val artist = CatalogueEntry("spotify:artist:1234567890123456789012", "Daft Punk", "", "", CatalogueKind.ARTIST)
        val track = CatalogueEntry("spotify:track:1234567890123456789012", "Get Lucky", "Daft Punk", "", CatalogueKind.TRACK)
        val song = SongsModel(1, "Get Lucky", "Random Access Memories", "Daft Punk", "", track.uri, "1234567890123456789012")
        val album = AlbumsModel(1, "Daft Punk", "", "Random Access Memories", "2013-05-17", "album", "4m2880jivSbbyEGAKfITCa")
        val details = CatalogueDetails(
            entry = artist,
            sections = listOf(CatalogueSection(CatalogueSectionKind.SONGS, listOf(track))),
            artistOverview = ArtistOverviewModel(
                id = "1234567890123456789012",
                name = "Daft Punk",
                verified = true,
                monthlyListeners = 20_000_000L,
                biography = "French electronic duo.",
                topTracks = listOf(ArtistTrackUi(song, 1_500_000_000L)),
                popularReleases = listOf(album),
                relatedArtists = listOf(ArtistsModel("Justice", "", "related123")),
            ),
        )

        rule.setContent {
            MaterialTheme {
                GuestArtistDetailScreen(
                    selected = artist,
                    detail = details,
                    loading = false,
                    failed = false,
                    errorMessageRes = app.myspoti.engine.R.string.page_load_failed,
                    isSaved = false,
                    playbackFailureCard = null,
                    onBack = {},
                    onRetry = {},
                    onToggleSaved = { toggledSave++ },
                    onLogin = {},
                    onPlayTracks = { _, _, _ -> played++ },
                    onOpenEntry = {},
                    onAddToPlaylist = {},
                )
            }
        }

        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        rule.onAllNodesWithText("Daft Punk").onFirst().assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(app.myspoti.engine.R.string.verified_artist)).assertIsDisplayed()
        rule.onNodeWithContentDescription(ctx.getString(app.myspoti.engine.R.string.immersive_shell_play)).performClick()
        rule.onNodeWithContentDescription(ctx.getString(app.myspoti.engine.R.string.guest_save)).performClick()
        rule.runOnIdle {
            assertEquals(1, played)
            assertEquals(1, toggledSave)
        }
    }

    @Test fun guestAlbumDetailRendersImmersiveSleeveHeaderAndTracks() {
        var played = 0
        var toggledSave = 0
        val album = CatalogueEntry("spotify:album:4m2880jivSbbyEGAKfITCa", "Random Access Memories", "Daft Punk", "", CatalogueKind.ALBUM)
        val track = CatalogueEntry("spotify:track:1234567890123456789012", "Give Life Back to Music", "Daft Punk", "", CatalogueKind.TRACK)
        val details = CatalogueDetails(
            entry = album,
            sections = listOf(CatalogueSection(CatalogueSectionKind.SONGS, listOf(track))),
            metaLine = "Album • 2013 • 13 songs",
        )

        rule.setContent {
            MaterialTheme {
                GuestContextDetailScreen(
                    selected = album,
                    detail = details,
                    loading = false,
                    failed = false,
                    errorMessageRes = app.myspoti.engine.R.string.page_load_failed,
                    isSaved = false,
                    loadingMore = false,
                    moreFailed = false,
                    playbackFailureCard = null,
                    onBack = {},
                    onRetry = {},
                    onToggleSaved = { toggledSave++ },
                    onLogin = {},
                    onPlayTracks = { _, _, _ -> played++ },
                    onOpenEntry = {},
                    onAddToPlaylist = {},
                    onLoadMore = {},
                )
            }
        }

        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        rule.onAllNodesWithText("Random Access Memories").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Album • 2013 • 13 songs").assertIsDisplayed()
        rule.onNodeWithText("Give Life Back to Music").assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(app.myspoti.engine.R.string.immersive_shell_play)).performClick()
        rule.onNodeWithContentDescription(ctx.getString(app.myspoti.engine.R.string.guest_save)).performClick()
        rule.runOnIdle {
            assertEquals(1, played)
            assertEquals(1, toggledSave)
        }
    }
}
