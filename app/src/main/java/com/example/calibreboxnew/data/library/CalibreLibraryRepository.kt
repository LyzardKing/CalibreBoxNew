package com.example.calibreboxnew.data.library

import android.content.Context
import android.util.Log
import com.example.calibreboxnew.data.auth.DropboxApi
import com.example.calibreboxnew.data.auth.DropboxApiException
import com.example.calibreboxnew.data.network.NetworkMonitor
import com.example.calibreboxnew.data.settings.LibrarySyncMetadata
import com.example.calibreboxnew.data.settings.SettingsRepository
import com.example.calibreboxnew.db.CalibreMetadata
import com.example.calibreboxnew.db.GetAllBookDetails
import com.example.calibreboxnew.db.GetBookDetailsById
import com.example.calibreboxnew.model.BookDetails
import com.example.calibreboxnew.model.BookListItem
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.utils.calibreFormats
import com.example.calibreboxnew.utils.calibreLanguages
import com.example.calibreboxnew.utils.parseBookFormats
import com.example.calibreboxnew.utils.parseIdentifiers
import com.example.calibreboxnew.utils.parseTags
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LibrarySyncState(
    val isSyncing: Boolean = false,
    val hasData: Boolean = false,
    val isOffline: Boolean = false,
    val lastSyncedAt: Long? = null,
    val errorMessage: String? = null
)

/**
 * Offline-first repository for a Calibre metadata library. Cached books are emitted
 * immediately; sync downloads metadata.db to a temp file, validates it, and swaps atomically.
 * A failed sync never clears existing data.
 */
class CalibreLibraryRepository(
    private val context: Context,
    private val libraryId: String,
    private val dropboxApi: DropboxApi,
    private val networkMonitor: NetworkMonitor,
    private val settingsRepository: SettingsRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val database = LibraryDatabase(context, libraryId)
    private val syncMutex = Mutex()
    private val dbMutex = Mutex()

    private val _books = MutableStateFlow<List<BookListItem>>(emptyList())
    val books: StateFlow<List<BookListItem>> = _books.asStateFlow()

    private val _syncState = MutableStateFlow(LibrarySyncState())
    val syncState: StateFlow<LibrarySyncState> = _syncState.asStateFlow()

    /**
     * Emits cached data (if any) and then refreshes from the remote when online.
     * Safe to call repeatedly; pull-to-refresh uses [forceDownload] for shared links.
     */
    suspend fun sync(library: Library, forceDownload: Boolean = false) = syncMutex.withLock {
        _syncState.update { it.copy(isSyncing = true, errorMessage = null) }

        val metadata = settingsRepository.getSyncMetadata(libraryId)
        val hasLocalData = loadCachedIntoState()
        if (hasLocalData && metadata.lastSyncedAt > 0) {
            _syncState.update { it.copy(lastSyncedAt = metadata.lastSyncedAt) }
        }

        if (!networkMonitor.isCurrentlyOnline()) {
            _syncState.update { state ->
                state.copy(
                    isSyncing = false,
                    isOffline = true,
                    errorMessage = if (state.hasData) null else "You're offline and this library has not been downloaded yet."
                )
            }
            return@withLock
        }

        try {
            val remote = if (library.sharedLinkUrl == null) {
                dropboxApi.getFileMetadata(metadataRemotePath(library))
            } else {
                null
            }
            val upToDate = hasLocalData && when {
                library.sharedLinkUrl != null -> !forceDownload
                remote != null && !forceDownload -> remote.contentHash != null &&
                    remote.contentHash == metadata.contentHash
                else -> false
            }

            if (upToDate) {
                val checked = metadata.copy(lastCheckedAt = System.currentTimeMillis())
                settingsRepository.saveSyncMetadata(libraryId, checked)
                _syncState.update {
                    it.copy(isSyncing = false, isOffline = false, errorMessage = null, hasData = true)
                }
                return@withLock
            }

            val temp = database.tempFile
            temp.parentFile?.mkdirs()
            temp.delete()
            try {
                withContext(ioDispatcher) {
                    temp.outputStream().use { output ->
                        if (library.sharedLinkUrl != null) {
                            dropboxApi.downloadSharedFile(library.sharedLinkUrl, "metadata.db", output)
                        } else {
                            dropboxApi.downloadFile(metadataRemotePath(library), output)
                        }
                    }
                }
                if (!withContext(ioDispatcher) { LibraryDatabase.validate(temp) }) {
                    throw IllegalStateException("Downloaded library database is invalid or incomplete.")
                }
                dbMutex.withLock {
                    withContext(ioDispatcher) { database.replaceWith(temp) }
                }
                val hasData = loadCachedIntoState()
                val now = System.currentTimeMillis()
                settingsRepository.saveSyncMetadata(
                    libraryId,
                    LibrarySyncMetadata(
                        contentHash = remote?.contentHash,
                        lastSyncedAt = now,
                        lastCheckedAt = now
                    )
                )
                _syncState.update {
                    it.copy(
                        isSyncing = false,
                        isOffline = false,
                        hasData = hasData,
                        lastSyncedAt = now,
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
        } catch (e: Exception) {
            Log.w(TAG, "Library sync failed for $libraryId", e)
            _syncState.update {
                it.copy(
                    isSyncing = false,
                    isOffline = false,
                    errorMessage = friendlyMessage(e, library)
                )
            }
        }
    }

    suspend fun getBookDetails(bookId: Long): BookDetails? = dbMutex.withLock {
        withContext(ioDispatcher) {
            val db = ensureOpen()
            if (db == null) {
                Log.w(TAG, "Book details requested before library DB was available")
                null
            } else {
                db.bookQueries.getBookDetailsById(bookId).executeAsOneOrNull()?.toBookDetails()
            }
        }
    }

    suspend fun deleteLocalData() = syncMutex.withLock {
        dbMutex.withLock {
            withContext(ioDispatcher) { database.deleteLocalFiles() }
        }
        _books.value = emptyList()
        _syncState.value = LibrarySyncState()
    }

    private suspend fun loadCachedIntoState(): Boolean = dbMutex.withLock {
        withContext(ioDispatcher) {
            val db = ensureOpen()
            if (db == null) {
                _books.value = emptyList()
                _syncState.update { it.copy(hasData = false) }
                false
            } else {
                val books = db.bookQueries.getAllBookDetails().executeAsList().map { it.toBookListItem() }
                _books.value = books
                _syncState.update { it.copy(hasData = true) }
                true
            }
        }
    }

    private fun ensureOpen(): CalibreMetadata? {
        if (database.isOpen) return database.open()
        if (!database.hasValidFile()) {
            if (database.file.exists()) {
                Log.w(TAG, "Cached library database is corrupt; removing it.")
                database.deleteLocalFiles()
            }
            return null
        }
        return try {
            database.open()
        } catch (e: Exception) {
            Log.e(TAG, "Could not open library database", e)
            database.deleteLocalFiles()
            null
        }
    }

    private fun metadataRemotePath(library: Library): String =
        "/${library.dropboxPath.trim('/')}/metadata.db".replace("//", "/")

    private fun friendlyMessage(error: Throwable, library: Library): String {
        val raw = error.message.orEmpty()
        return when {
            raw.contains("not_found", ignoreCase = true) ->
                "Library not found at '${library.dropboxPath}'. Check the path."
            raw.contains("insufficient_permissions", ignoreCase = true) ||
                raw.contains("access_error", ignoreCase = true) ->
                "You don't have permission to access this library."
            error is DropboxApiException && library.sharedLinkUrl != null ->
                "Failed to access the shared library. The link may be invalid or expired."
            raw.isNotBlank() -> "Could not refresh library: $raw"
            else -> "Could not refresh library. Check your connection and try again."
        }
    }

    private fun GetAllBookDetails.toBookListItem(): BookListItem = BookListItem(
        id = id,
        title = title,
        path = path,
        hasCover = has_cover == true,
        description = comment,
        authors = authors?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty(),
        languages = calibreLanguages(languages),
        formats = calibreFormats(formatsAndFiles)
    )

    private fun GetBookDetailsById.toBookDetails(): BookDetails = BookDetails(
        id = id,
        title = title,
        authors = authors.split(',').map(String::trim).filter(String::isNotEmpty),
        descriptionHtml = comment?.takeIf(String::isNotBlank),
        path = path,
        hasCover = has_cover == true,
        formats = parseBookFormats(formatsAndFiles, formatSizes),
        languages = languages.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).distinct(),
        series = seriesName.takeIf(String::isNotBlank),
        seriesIndex = series_index?.takeIf { seriesName.isNotBlank() },
        publisher = publisher.takeIf(String::isNotBlank),
        tags = parseTags(tags),
        published = pubdate?.takeIf(String::isNotBlank),
        added = timestamp?.takeIf(String::isNotBlank),
        rating = rating?.toInt()?.takeIf { it > 0 },
        identifiers = parseIdentifiers(identifiers),
        isbn = isbn?.takeIf(String::isNotBlank)
    )

    private companion object {
        const val TAG = "CalibreLibraryRepository"
    }
}
