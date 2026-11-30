package com.music.spotui.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.catalogue.CatalogueEntry
import com.music.spotui.data.catalogue.CatalogueKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class GuestSavedLibraryTest {
    private val prefs get() = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("guest_saved_test", Context.MODE_PRIVATE)
    private fun entry(kind: CatalogueKind) = CatalogueEntry("spotify:${kind.name.lowercase()}:${"A".repeat(22)}", "Title", "Artist", "", kind)

    @Before fun reset() { prefs.edit().clear().commit() }

    @Test fun saveDeduplicatesAndPersistsAcrossInstances() = runBlocking {
        val first = GuestSavedLibraryStore(prefs)
        val track = entry(CatalogueKind.TRACK)
        assertTrue(first.setSaved(track, true))
        assertTrue(first.setSaved(track, true))
        assertTrue(first.setSaved(entry(CatalogueKind.ALBUM), true))
        val restored = GuestSavedLibraryStore(prefs)
        restored.load()
        assertEquals(listOf(entry(CatalogueKind.ALBUM), track), restored.entries.value)
        assertTrue(restored.setSaved(track, false))
        assertEquals(listOf(entry(CatalogueKind.ALBUM)), restored.entries.value)
    }

    @Test fun rejectsInvalidIdentifiersAndSkipsCorruptEntries() = runBlocking {
        val store = GuestSavedLibraryStore(prefs)
        assertFalse(store.setSaved(entry(CatalogueKind.ARTIST).copy(uri = "https://example.com/audio"), true))
        assertFalse(store.setSaved(entry(CatalogueKind.ARTIST).copy(uri = "spotify:track:${"A".repeat(22)}"), true))
        assertTrue(GuestSavedLibraryStore.decode("not json").isEmpty())
        assertTrue(store.entries.value.isEmpty())
    }

    @Test fun persistsAtomicallyToFileAndMigratesLegacySharedPreferencesOnce() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val target = java.io.File(ctx.filesDir, "guest_saved_library_migration_test.json")
        target.delete()
        try {
            val legacy = entry(CatalogueKind.TRACK)
            val legacyStore = GuestSavedLibraryStore(prefs)
            assertTrue(legacyStore.setSaved(legacy, true))
            assertTrue(prefs.contains("entries"))

            // First load with file target migrates legacy prefs atomically and clears the legacy key.
            val migrated = GuestSavedLibraryStore(file = target, legacyPreferences = prefs)
            migrated.load()
            assertEquals(listOf(legacy), migrated.entries.value)
            assertTrue(target.isFile)
            assertFalse(prefs.contains("entries"))

            // Subsequent writes persist to file and survive reload in a new instance.
            val album = entry(CatalogueKind.ALBUM)
            assertTrue(migrated.setSaved(album, true))
            val reloaded = GuestSavedLibraryStore(file = target, legacyPreferences = prefs)
            reloaded.load()
            assertEquals(listOf(album, legacy), reloaded.entries.value)
        } finally {
            target.delete()
        }
    }
}
