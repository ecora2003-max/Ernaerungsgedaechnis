package de.ernaehrung.demo

import android.app.Application
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID

/** This application is packaged only into the explicit visual QA subject. */
class VisualSandboxApplication : Application() {
    private val session = UUID.randomUUID().toString()
    private val sessionRoot by lazy {
        File(cacheDir, "visual-$session").also { check(it.mkdir()) }
    }
    // Recipe checkpoint and model configuration readers use applicationContext.noBackupFilesDir.
    private val privateFiles by lazy { File(sessionRoot, "no_backup").also { check(it.mkdir()) } }

    override fun getNoBackupFilesDir(): File = privateFiles

    override fun getDatabasePath(name: String): File {
        require(name.matches(Regex("[A-Za-z0-9._-]{1,120}")) && name != "." && name != "..")
        return File(sessionRoot, name)
    }

    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
        super.openOrCreateDatabase(getDatabasePath(name).absolutePath, mode, factory)

    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                      errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
        super.openOrCreateDatabase(getDatabasePath(name).absolutePath, mode, factory, errorHandler)

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        super.getSharedPreferences("visual-${session}_$name", mode)
}
