package com.example.calibreboxnew.data.download

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Remembers where downloaded books were saved so they can be opened again offline. */
class DownloadStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    "downloads.db",
    null,
    1
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE downloads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id TEXT NOT NULL,
                book_key TEXT NOT NULL,
                format TEXT NOT NULL,
                display_name TEXT NOT NULL,
                uri TEXT NOT NULL,
                saved_at INTEGER NOT NULL,
                UNIQUE(library_id, book_key, format)
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(file: DownloadedFile) {
        val values = ContentValues().apply {
            put("library_id", file.libraryId)
            put("book_key", file.bookKey)
            put("format", file.format.uppercase())
            put("display_name", file.displayName)
            put("uri", file.uri)
            put("saved_at", file.savedAt)
        }
        writableDatabase.insertWithOnConflict("downloads", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAll(libraryId: String, bookKey: String): List<DownloadedFile> {
        val result = mutableListOf<DownloadedFile>()
        readableDatabase.query(
            "downloads",
            arrayOf("library_id", "book_key", "format", "display_name", "uri", "saved_at"),
            "library_id = ? AND book_key = ?",
            arrayOf(libraryId, bookKey),
            null,
            null,
            "format COLLATE NOCASE"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += DownloadedFile(
                    libraryId = cursor.getString(0),
                    bookKey = cursor.getString(1),
                    format = cursor.getString(2),
                    displayName = cursor.getString(3),
                    uri = cursor.getString(4),
                    savedAt = cursor.getLong(5)
                )
            }
        }
        return result
    }

    fun deleteAll(libraryId: String? = null) {
        if (libraryId == null) {
            writableDatabase.delete("downloads", null, null)
        } else {
            writableDatabase.delete("downloads", "library_id = ?", arrayOf(libraryId))
        }
    }
}
