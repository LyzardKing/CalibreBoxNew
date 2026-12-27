package com.example.calibreboxnew.data.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.example.calibreboxnew.db.CalibreMetadata
import java.io.File

/**
 * Owns one library's downloaded Calibre metadata.db. The file is replaced atomically after
 * a validated download, and only one connection is kept open per library.
 */
internal class LibraryDatabase(
    private val context: Context,
    private val libraryId: String
) {
    private var driver: AndroidSqliteDriver? = null
    private var database: CalibreMetadata? = null

    val file: File
        get() = context.getDatabasePath("metadata_$libraryId.db")

    val tempFile: File
        get() = File(file.parentFile, "metadata_$libraryId.db.tmp")

    val isOpen: Boolean
        get() = database != null

    fun hasValidFile(): Boolean = file.exists() && file.length() > 0 && validate(file)

    fun open(): CalibreMetadata {
        database?.let { return it }
        val callback = object : SupportSQLiteOpenHelper.Callback(version = 1) {
            override fun onCreate(db: SupportSQLiteDatabase) = Unit
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val newDriver = AndroidSqliteDriver(
            schema = CalibreMetadata.Schema,
            context = context,
            name = "metadata_$libraryId.db",
            callback = callback
        )
        driver = newDriver
        return CalibreMetadata(newDriver).also { database = it }
    }

    fun close() {
        runCatching { driver?.close() }
        driver = null
        database = null
    }

    /** Closes the connection and replaces the database file with a validated temp download. */
    fun replaceWith(temp: File) {
        close()
        deleteSidecarFiles()
        val target = file
        target.parentFile?.mkdirs()
        java.nio.file.Files.move(
            temp.toPath(),
            target.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE
        )
    }

    fun deleteLocalFiles() {
        close()
        file.delete()
        tempFile.delete()
        deleteSidecarFiles()
    }

    private fun deleteSidecarFiles() {
        File("${file.path}-journal").delete()
        File("${file.path}-wal").delete()
        File("${file.path}-shm").delete()
    }

    companion object {
        private const val TAG = "LibraryDatabase"

        fun validate(file: File): Boolean {
            if (!file.exists() || file.length() == 0L) return false
            var db: SQLiteDatabase? = null
            return try {
                db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
                val quickCheck = db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)
                }
                val hasBooksTable = db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name='books'",
                    null
                ).use { it.count > 0 }
                quickCheck && hasBooksTable
            } catch (e: Exception) {
                Log.w(TAG, "SQLite validation failed for ${file.name}", e)
                false
            } finally {
                runCatching { db?.close() }
            }
        }
    }
}
