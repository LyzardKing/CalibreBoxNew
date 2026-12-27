package com.example.calibreboxnew.cache

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.example.calibreboxnew.CalibreBoxApp
import com.example.calibreboxnew.data.auth.DropboxAuthState
import com.example.calibreboxnew.model.LibrarySourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first

class CoverCacheWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val libraryId = inputData.getString(KEY_LIBRARY_ID)
        if (libraryId == null) {
            Log.e(TAG, "Library ID is missing. Cannot cache covers.")
            return Result.failure()
        }
        val container = (applicationContext as CalibreBoxApp).container
        val library = container.settingsRepository.getLibrary(libraryId)
        if (library == null) {
            Log.e(TAG, "Library $libraryId no longer exists. Cannot cache covers.")
            return Result.failure()
        }
        if (library.sourceType != LibrarySourceType.DROPBOX) return Result.success()

        if (container.dropboxSession.authState.value == DropboxAuthState.SignedOut ||
            container.dropboxSession.authState.value == DropboxAuthState.Expired
        ) {
            container.dropboxSession.restore()
        }
        if (container.dropboxSession.client() == null) {
            Log.w(TAG, "Dropbox is not signed in; skipping cover caching.")
            return Result.success()
        }

        val repository = container.calibreRepository(libraryId)
        repository.sync(library)
        val books = repository.books.value.filter { it.hasCover }
        if (books.isEmpty()) return Result.success()

        var coversReady = 0
        books.chunked(MAX_PARALLEL_DOWNLOADS).forEach { batch ->
            coversReady += coroutineScope {
                batch.map { book ->
                    async {
                        try {
                            val request = ImageRequest.Builder(applicationContext)
                                .data(
                                    DropboxCover(
                                        libraryId = libraryId,
                                        path = dropboxCoverPath(library, book.path),
                                        sharedLinkUrl = library.sharedLinkUrl
                                    )
                                )
                                .build()
                            val result = container.coverImageLoader.execute(request)
                            result is SuccessResult
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to cache cover for '${book.title}' (ID: ${book.id})", e)
                            false
                        }
                    }
                }.awaitAll().count { it }
            }
        }
        Log.d(TAG, "Background caching finished. Covers ready: $coversReady/${books.size}")
        return Result.success()
    }

    companion object {
        const val KEY_LIBRARY_ID = "libraryId"
        private const val TAG = "CoverCacheWorker"
        private const val MAX_PARALLEL_DOWNLOADS = 4
    }
}
