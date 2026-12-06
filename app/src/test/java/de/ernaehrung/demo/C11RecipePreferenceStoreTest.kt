package de.ernaehrung.demo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.C11RecipePreferenceStore
import de.ernaehrung.demo.data.local.C11RecipePreferences
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class C11RecipePreferenceStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val file: File get() = File(context.noBackupFilesDir, "c11_recipe_wishes.properties")

    @Before fun clearBefore() = clear()
    @After fun clearAfter() = clear()
    private fun clear() {
        listOf("", ".new", ".bak").forEach { suffix -> File(file.path + suffix).delete() }
    }

    @Test fun missingFileMeansNoWishes() {
        assertEquals(C11RecipePreferences(), C11RecipePreferenceStore(context).read())
        assertFalse(file.exists())
    }

    @Test fun explicitSaveIsDurableAcrossStoreInstancesAndKeepsUnicode() {
        val wishes = C11RecipePreferences("  Äpfel 🍎  ", "Fenchel", "  südindisch\nmediterran  ", 25)
        assertTrue(C11RecipePreferenceStore(context).save(wishes))
        val expected = C11RecipePreferences("Äpfel 🍎", "Fenchel", "südindisch\nmediterran", 25)
        assertEquals(expected, C11RecipePreferenceStore(context).read())
        assertTrue(file.exists())
        assertFalse(expected.toString().contains("Fenchel"))
    }

    @Test fun invalidSettingsCannotOverwritePreviouslySavedWishes() {
        val store = C11RecipePreferenceStore(context)
        val valid = C11RecipePreferences(likes = "Pilze", maxMinutes = 20)
        assertTrue(store.save(valid))
        assertFalse(store.save(valid.copy(maxMinutes = 0)))
        assertFalse(store.save(valid.copy(maxMinutes = 481)))
        assertFalse(store.save(valid.copy(dislikes = "x".repeat(C11RecipePreferences.MAX_TEXT_LENGTH + 1))))
        assertEquals(valid, C11RecipePreferenceStore(context).read())
    }

    @Test fun clearWorksAndDoesNotRequireAnyWishes() {
        val store = C11RecipePreferenceStore(context)
        assertTrue(store.save(C11RecipePreferences("Kartoffeln", "Bohnen", "saisonal", 45)))
        assertTrue(store.save(C11RecipePreferences()))
        assertEquals(C11RecipePreferences(), C11RecipePreferenceStore(context).read())
    }

    @Test fun corruptStoredDataIsNotSilentlyInterpretedAsEmpty() {
        file.writeText("version=1\nminutes=not-a-number\nlikes=some personal wish")
        try {
            C11RecipePreferenceStore(context).read()
            fail("Invalid persisted file must surface a read error")
        } catch (_: IOException) {
            // Expected: no content from personal wishes exposed in logs/errors.
        }
        assertTrue(C11RecipePreferenceStore(context).save(C11RecipePreferences()))
        assertEquals(C11RecipePreferences(), C11RecipePreferenceStore(context).read())
    }
}
