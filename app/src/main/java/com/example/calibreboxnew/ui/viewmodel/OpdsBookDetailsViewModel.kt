package com.example.calibreboxnew.ui.viewmodel

import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.calibreboxnew.AppContainer
import com.example.calibreboxnew.data.download.DownloadRequest
import com.example.calibreboxnew.data.download.DownloadSource
import com.example.calibreboxnew.data.download.DownloadState
import com.example.calibreboxnew.data.download.DownloadedFile
import com.example.calibreboxnew.data.download.downloadKey as makeDownloadKey
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.opds.OpdsBook
import com.example.calibreboxnew.opds.OpdsLink
import com.example.calibreboxnew.ui.book.BookDetailsEvent
import com.example.calibreboxnew.ui.book.DetailsFormatUi
import com.example.calibreboxnew.utils.formatFileSize
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class OpdsBookDetailsUiState(
    val isLoading: Boolean = true,
    val library: Library? = null,
    val book: OpdsBook? = null,
    val formats: List<DetailsFormatUi> = emptyList(),
    val errorMessage: String? = null,
    val pendingReadFormat: String? = null
)

class OpdsBookDetailsViewModel(
    private val container: AppContainer,
    private val libraryId: String,
    private val bookId: Long
) : ViewModel() {

    private val _state = MutableStateFlow(OpdsBookDetailsUiState())
    val state: StateFlow<OpdsBookDetailsUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<BookDetailsEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BookDetailsEvent> = _events.asSharedFlow()

    private val bookKey = bookId.toString()
    private var allDownloadStates: Map<String, DownloadState> = emptyMap()
    private var downloadedByFormat: Map<String, DownloadedFile> = emptyMap()

    init {
        viewModelScope.launch {
            combine(
                container.downloadRepository.states,
                container.downloadRepository.observeDownloaded(libraryId, bookKey)
            ) { states, downloaded ->
                states to downloaded
            }.collect { (states, downloaded) ->
                allDownloadStates = states
                downloadedByFormat = downloaded.associateBy { it.format.uppercase() }
                rebuildFormats()
                checkPendingRead()
            }
        }
        viewModelScope.launch {
            val library = container.settingsRepository.getLibrary(libraryId)
            if (library == null) {
                _state.update { it.copy(isLoading = false, errorMessage = "Library not found.") }
                return@launch
            }
            _state.update { it.copy(library = library) }
            val repository = container.opdsRepository(libraryId)
            var book = repository.getCachedBook(bookId)
            if (book == null) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Book details aren't cached. Return to the catalog and refresh."
                    )
                }
                return@launch
            }
            _state.update { it.copy(isLoading = false, book = book, errorMessage = null) }
            rebuildFormats()

            if (!book.detailsUrl.isNullOrBlank()) {
                if (container.networkMonitor.isCurrentlyOnline()) {
                    try {
                        val detailed = repository.loadDetails(book)
                        book = detailed
                        _state.update { it.copy(book = detailed, errorMessage = null) }
                        rebuildFormats()
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        _state.update {
                            it.copy(errorMessage = e.message ?: "Could not load book details.")
                        }
                    }
                } else if (book.acquisitions.isEmpty()) {
                    _state.update {
                        it.copy(errorMessage = "You're offline. Download links for this book haven't been cached yet.")
                    }
                }
            }
        }
    }

    fun read() {
        val book = _state.value.book ?: return
        val acquisitions = book.acquisitions
        val preferred = acquisitions.firstOrNull { extensionFor(it) == "epub" }
            ?: acquisitions.firstOrNull { extensionFor(it) == "pdf" }
            ?: acquisitions.firstOrNull { extensionFor(it) == "mobi" }
            ?: acquisitions.firstOrNull()
        if (preferred == null) {
            emit(BookDetailsEvent.Message("This book has no downloadable formats."))
            return
        }
        readFormat(extensionFor(preferred))
    }

    fun readFormat(formatKey: String) {
        val link = findLink(formatKey) ?: return
        val key = extensionFor(link).uppercase()
        val existing = downloadedByFormat[key]
        if (existing != null) {
            emit(BookDetailsEvent.Open(existing.uri, mimeTypeFor(link)))
            return
        }
        val completedUri = (allDownloadStates[makeDownloadKey(libraryId, bookKey, key)] as? DownloadState.Completed)?.uri
        if (completedUri != null) {
            emit(BookDetailsEvent.Open(completedUri, mimeTypeFor(link)))
            return
        }
        _state.update { it.copy(pendingReadFormat = key) }
        enqueue(link)
        checkPendingRead()
    }

    fun download(formatKey: String) {
        val link = findLink(formatKey) ?: return
        enqueue(link)
    }

    private fun enqueue(link: OpdsLink) {
        val book = _state.value.book ?: return
        val extension = extensionFor(link)
        val safeTitle = book.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "book" }
        val request = DownloadRequest(
            libraryId = libraryId,
            bookKey = bookKey,
            format = extension.uppercase(),
            displayName = "$safeTitle.$extension",
            mimeType = mimeTypeFor(link),
            source = DownloadSource.Opds(link.href)
        )
        container.downloadRepository.enqueue(request)
    }

    fun openWith(formatKey: String) {
        val link = findLink(formatKey) ?: return
        val file = downloadedByFormat[formatKey.uppercase()]
        if (file == null) {
            emit(BookDetailsEvent.Message("Download the file first to open it with another app."))
            return
        }
        emit(BookDetailsEvent.Open(file.uri, mimeTypeFor(link)))
    }

    fun share(formatKey: String) {
        val link = findLink(formatKey) ?: return
        val file = downloadedByFormat[formatKey.uppercase()]
        if (file == null) {
            emit(BookDetailsEvent.Message("Download the file first to share it."))
            return
        }
        emit(BookDetailsEvent.Share(file.uri, mimeTypeFor(link), file.displayName))
    }

    private fun rebuildFormats() {
        val book = _state.value.book ?: return
        val formats = book.acquisitions
            .distinctBy { extensionFor(it) }
            .map { link ->
                val extension = extensionFor(link)
                val formatKey = extension.uppercase()
                val size = link.length?.toLongOrNull()?.let(::formatFileSize)
                val detail = listOfNotNull(
                    link.title?.takeIf { it.isNotBlank() && !it.equals(formatKey, ignoreCase = true) },
                    link.type?.substringBefore(';')?.takeIf { it.isNotBlank() },
                    size
                ).joinToString(" · ").takeIf(String::isNotBlank)
                val downloaded = downloadedByFormat[formatKey] != null
                DetailsFormatUi(
                    key = formatKey,
                    label = formatKey,
                    detail = detail,
                    downloadState = allDownloadStates[makeDownloadKey(libraryId, bookKey, formatKey)],
                    isDownloaded = downloaded,
                    canOpenWith = downloaded,
                    canShare = downloaded,
                    canSendToKobo = false
                )
            }
        _state.update { it.copy(formats = formats) }
    }

    private fun checkPendingRead() {
        val pending = _state.value.pendingReadFormat ?: return
        val fileUri = downloadedByFormat[pending]?.uri
        val downloadState = allDownloadStates[makeDownloadKey(libraryId, bookKey, pending)]
        val uri = fileUri ?: (downloadState as? DownloadState.Completed)?.uri
        if (uri != null) {
            val link = findLink(pending)
            _state.update { it.copy(pendingReadFormat = null) }
            emit(BookDetailsEvent.Open(uri, if (link != null) mimeTypeFor(link) else mimeTypeForExtension(pending)))
        } else if (downloadState is DownloadState.Failed) {
            _state.update { it.copy(pendingReadFormat = null) }
            emit(BookDetailsEvent.Message("Download failed: ${downloadState.message}"))
        }
    }

    private fun findLink(key: String): OpdsLink? {
        val book = _state.value.book ?: return null
        return book.acquisitions.firstOrNull { extensionFor(it).equals(key, ignoreCase = true) }
    }

    private fun extensionFor(link: OpdsLink): String {
        val mimeType = link.type?.substringBefore(';')?.lowercase(Locale.ROOT)
        return when (mimeType) {
            "application/epub+zip" -> "epub"
            "application/x-mobipocket-ebook" -> "mobi"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "text/html" -> "html"
            else -> link.href.substringBefore('?').substringAfterLast('/')
                .substringAfterLast('.', "")
                .takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
                ?.lowercase(Locale.ROOT)
                ?: "bin"
        }
    }

    private fun mimeTypeFor(link: OpdsLink): String =
        link.type?.substringBefore(';')?.takeIf(String::isNotBlank)
            ?: mimeTypeForExtension(extensionFor(link))

    private fun mimeTypeForExtension(extension: String): String {
        val ext = extension.lowercase()
        return when (ext) {
            "epub" -> "application/epub+zip"
            "mobi" -> "application/x-mobipocket-ebook"
            "pdf" -> "application/pdf"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }

    private fun emit(event: BookDetailsEvent) {
        _events.tryEmit(event)
    }
}
