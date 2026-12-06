package de.ernaehrung.demo.data.local

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties

/**
 * Optional culinary wishes, never medical exclusions. The latter remain in the
 * separately confirmed and versioned personal-restriction store.
 */
data class C11RecipePreferences(
    val likes: String = "",
    val dislikes: String = "",
    val cuisine: String = "",
    val maxMinutes: Int? = null,
) {
    internal fun normalized() = copy(likes = likes.trim(), dislikes = dislikes.trim(), cuisine = cuisine.trim())

    internal fun isValid(): Boolean =
        listOf(likes, dislikes, cuisine).all { it.length <= MAX_TEXT_LENGTH } &&
            (maxMinutes == null || maxMinutes in MIN_MINUTES..MAX_MINUTES)

    // Free text can contain sensitive personal information; don't log values by default.
    override fun toString(): String = "C11RecipePreferences(<private>)"

    companion object {
        const val MAX_TEXT_LENGTH = 240
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 480
    }
}

/**
 * Small, private, per-installation store. No Room schema change; no backup/export
 * or networking. Explicit save is the only write. All instances in this
 * single-process app share one lock and read the last atomically written file.
 */
class C11RecipePreferenceStore(context: Context) {
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, "c11_recipe_wishes.properties"))

    /**
     * A missing file means no wishes yet. An unreadable/invalid existing file
     * is a distinct error, so callers must not silently report wishes applied.
     */
    @Throws(IOException::class)
    fun read(): C11RecipePreferences = synchronized(lock) { readLocked() }

    private fun readLocked(): C11RecipePreferences {
        val fields = Properties()
        try {
            file.openRead().use { fields.load(it) }
        } catch (_: FileNotFoundException) {
            if (!file.baseFile.exists()) return C11RecipePreferences()
            throw IOException("Lokale Rezeptwünsche sind nicht lesbar.")
        } catch (_: Exception) {
            throw IOException("Lokale Rezeptwünsche sind nicht lesbar.")
        }
        val minutesText = fields.getProperty("minutes")
        val minutes = minutesText?.takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (fields.getProperty("version") != "1" || minutesText == null ||
            (minutesText.isNotEmpty() && minutes == null) ||
            !listOf("likes", "dislikes", "cuisine").all { fields.containsKey(it) }) {
            throw IOException("Lokale Rezeptwünsche sind nicht lesbar.")
        }
        return C11RecipePreferences(
            likes = fields.getProperty("likes"),
            dislikes = fields.getProperty("dislikes"),
            cuisine = fields.getProperty("cuisine"),
            maxMinutes = minutes,
        ).also {
            if (!it.isValid()) throw IOException("Lokale Rezeptwünsche sind nicht lesbar.")
        }.normalized()
    }

    /** Return true only if valid values can be read back from persistent storage. */
    fun save(value: C11RecipePreferences): Boolean = synchronized(lock) {
        if (!value.isValid()) return@synchronized false
        val normalized = value.normalized()
        val fields = Properties().apply {
            setProperty("version", "1")
            setProperty("likes", normalized.likes)
            setProperty("dislikes", normalized.dislikes)
            setProperty("cuisine", normalized.cuisine)
            setProperty("minutes", normalized.maxMinutes?.toString().orEmpty())
        }
        var pending: FileOutputStream? = null
        try {
            val stream = file.startWrite()
            pending = stream
            fields.store(stream, null)
            file.finishWrite(stream)
            pending = null
            readLocked() == normalized
        } catch (_: Exception) {
            pending?.let { runCatching { file.failWrite(it) } }
            false
        }
    }

    private companion object {
        val lock = Any()
    }
}
