package com.example.calibreboxnew.cache

// In app/src/main/java/com/example/calibreboxnew/cache/CoverCacheWorker.kt


import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.calibreboxnew.data.repositories.LibraryRepository
import com.example.calibreboxnew.db.DatabaseHelper
import com.example.calibreboxnew.dropbox.DropboxHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class CoverCacheWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return withContext(Dispatchers.IO) {
            val libraryId = inputData.getString("libraryId")
            if (libraryId == null) {
                Log.e("CoverCacheWorker", "Library ID is missing. Cannot cache covers.")
                return@withContext Result.failure()
            }
            val library = LibraryRepository(context).getLibraryById(libraryId)
            if (library == null) {
                Log.e("CoverCacheWorker", "Library $libraryId no longer exists. Cannot cache covers.")
                return@withContext Result.failure()
            }
            val calibreLibraryPath = library.dropboxPath

            // Ensure Dropbox client is initialized. This is crucial for background work.
            if (DropboxHelper.getClient() == null) {
                // Try to initialize from saved credential (with refresh token support)
                if (!DropboxHelper.initFromSavedCredential(context)) {
                    Log.e("CoverCacheWorker", "Dropbox client not initialized. Cannot fetch covers.")
                    return@withContext Result.failure()
                }
            }
            if (DropboxHelper.getClient() == null) {
                Log.e("CoverCacheWorker", "Dropbox client not initialized. Cannot fetch covers.")
                return@withContext Result.failure()
            }

            Log.d("CoverCacheWorker", "Starting background cover caching...")

            // Re-initialize DB to get the book list in the background thread
            DatabaseHelper.init(context, calibreLibraryPath, sharedLinkUrl = library.sharedLinkUrl, libraryId = libraryId)
            val books = DatabaseHelper.getBooks()

            if (books.isEmpty()) {
                Log.w("CoverCacheWorker", "No books found in the database. Nothing to cache.")
                return@withContext Result.success()
            }

            val booksWithCovers = books.filter { it.has_cover == true }
            val coversReady = booksWithCovers.chunked(MAX_PARALLEL_DOWNLOADS).sumOf { batch ->
                coroutineScope {
                    batch.map { book ->
                        async {
                            cacheCover(libraryId, calibreLibraryPath, library.sharedLinkUrl, book)
                        }
                    }.awaitAll().count { it }
                }
            }
            Log.d("CoverCacheWorker", "Background caching finished. Covers ready: $coversReady/${booksWithCovers.size}")
            return@withContext Result.success()
        }
    }

    private suspend fun cacheCover(
        libraryId: String,
        libraryPath: String,
        sharedLinkUrl: String?,
        book: com.example.calibreboxnew.db.GetAllBookDetails
    ): Boolean {
        return try {
            val cover = CoverCacheHelper.getOrLoadCover(
                context = context,
                libraryId = libraryId,
                bookId = book.id,
                isBackground = true
            ) {
                val coverPath = if (sharedLinkUrl != null) {
                    "${book.path}/cover.jpg"
                } else {
                    "/${libraryPath.trim('/')}/${book.path}/cover.jpg".replace("//", "/")
                }
                val outputStream = ByteArrayOutputStream()
                DropboxHelper.downloadThumbnail(
                    context = context,
                    path = coverPath,
                    outputStream = outputStream,
                    sharedLink = sharedLinkUrl
                )
                outputStream.toByteArray()
            }
            cover != null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e("CoverCacheWorker", "Failed to cache cover for '${book.title}' (ID: ${book.id})", e)
            false
        }
    }

    private companion object {
        const val MAX_PARALLEL_DOWNLOADS = 4
    }
}
