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
import com.example.calibreboxnew.dropbox.DropboxFileProvider
import com.example.calibreboxnew.model.BookDetails
import com.example.calibreboxnew.model.BookFormat
import com.example.calibreboxnew.model.Library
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

data class DropboxBookDetailsUiState(
    val isLoading: Boolean = true,
    val library: Library? = null,
    val book: BookDetails? = null,
    val formats: List<DetailsFormatUi> = emptyList(),
    val errorMessage: String? = null,
    val sendingKoboFormat: String? = null,
    val pendingReadFormat: String? = null
)

class BookDetailsViewModel(
    private val container: AppContainer,
    private val libraryId: String,
    private val bookId: Long
) : ViewModel() {

    private val _state = MutableStateFlow(DropboxBookDetailsUiState())
    val state: StateFlow<DropboxBookDetailsUiState> = _state.asStateFlow()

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
            val repository = container.calibreRepository(libraryId)
            var details = repository.getBookDetails(bookId)
            if (details == null) {
                repository.sync(library)
                details = repository.getBookDetails(bookId)
            }
            if (details == null) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Book details aren't available offline yet. Connect and refresh the library."
                    )
                }
            } else {
                _state.update { it.copy(isLoading = false, book = details, errorMessage = null) }
                rebuildFormats()
            }
        }
    }

    fun read() {
        val book = _state.value.book ?: return
        val preferred = book.formats.firstOrNull { it.format.equals("EPUB", ignoreCase = true) }
            ?: book.formats.firstOrNull { it.format.equals("PDF", ignoreCase = true) }
            ?: book.formats.firstOrNull { it.format.equals("MOBI", ignoreCase = true) }
            ?: book.formats.firstOrNull()
        if (preferred == null) {
            emit(BookDetailsEvent.Message("This book has no downloadable formats."))
            return
        }
        readFormat(preferred.format)
    }

    fun readFormat(formatKey: String) {
        val format = findFormat(formatKey) ?: return
        val key = format.format.uppercase()
        val existing = downloadedByFormat[key]
        if (existing != null) {
            emit(BookDetailsEvent.Open(existing.uri, mimeTypeFor(format.format)))
            return
        }
        val completedUri = (allDownloadStates[makeDownloadKey(libraryId, bookKey, key)] as? DownloadState.Completed)?.uri
        if (completedUri != null) {
            emit(BookDetailsEvent.Open(completedUri, mimeTypeFor(format.format)))
            return
        }
        _state.update { it.copy(pendingReadFormat = key) }
        download(format)
        checkPendingRead()
    }

    fun download(formatKey: String) {
        val format = findFormat(formatKey) ?: return
        download(format)
    }

    private fun download(format: BookFormat) {
        val library = _state.value.library ?: return
        val book = _state.value.book ?: return
        val mime = mimeTypeFor(format.format)
        val request = DownloadRequest(
            libraryId = libraryId,
            bookKey = bookKey,
            format = format.format.uppercase(),
            displayName = "${format.fileName}.${format.format.lowercase()}",
            mimeType = mime,
            source = DownloadSource.Dropbox(fullDropboxPath(library, book, format), library.sharedLinkUrl)
        )
        container.downloadRepository.enqueue(request)
    }

    fun openWith(formatKey: String) {
        val format = findFormat(formatKey) ?: return
        val uri = contentUriFor(format) ?: return
        emit(BookDetailsEvent.Open(uri, mimeTypeFor(format.format)))
    }

    fun share(formatKey: String) {
        val format = findFormat(formatKey) ?: return
        val uri = contentUriFor(format) ?: return
        val title = "${format.fileName}.${format.format.lowercase()}"
        emit(BookDetailsEvent.Share(uri, mimeTypeFor(format.format), title))
    }

    fun sendToKobo(formatKey: String) {
        val format = findFormat(formatKey) ?: return
        val library = _state.value.library ?: return
        val book = _state.value.book ?: return
        if (_state.value.sendingKoboFormat != null) return
        if (library.sharedLinkUrl != null) {
            emit(BookDetailsEvent.Message("Send to Kobo isn't available for shared links."))
            return
        }
        val fullPath = fullDropboxPath(library, book, format)
        _state.update { it.copy(sendingKoboFormat = format.format.uppercase()) }
        viewModelScope.launch {
            val success = container.koboSender.sendToKobo(fullPath)
            _state.update { it.copy(sendingKoboFormat = null) }
            emit(
                BookDetailsEvent.Message(
                    if (success) "Sent to Kobo via Dropbox" else "Failed to send to Kobo"
                )
            )
        }
    }

    private fun rebuildFormats() {
        val book = _state.value.book ?: return
        val formats = book.formats.map { format ->
            val formatKey = format.format.uppercase()
            val downloaded = downloadedByFormat[formatKey]
            DetailsFormatUi(
                key = formatKey,
                label = formatKey,
                detail = listOfNotNull(format.fileName, formatFileSize(format.sizeBytes))
                    .joinToString(" · ")
                    .takeIf(String::isNotBlank),
                downloadState = allDownloadStates[makeDownloadKey(libraryId, bookKey, formatKey)],
                isDownloaded = downloaded != null,
                canOpenWith = true,
                canShare = true,
                canSendToKobo = true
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
            _state.update { it.copy(pendingReadFormat = null) }
            emit(BookDetailsEvent.Open(uri, mimeTypeFor(pending)))
        } else if (downloadState is DownloadState.Failed) {
            _state.update { it.copy(pendingReadFormat = null) }
            emit(BookDetailsEvent.Message("Download failed: ${downloadState.message}"))
        }
    }

    private fun findFormat(key: String): BookFormat? =
        _state.value.book?.formats?.firstOrNull { it.format.equals(key, ignoreCase = true) }

    private fun fullDropboxPath(library: Library, book: BookDetails, format: BookFormat): String {
        val fileName = "${format.fileName}.${format.format.lowercase()}"
        return if (library.sharedLinkUrl != null) {
            "${book.path.trim('/')}/$fileName"
        } else {
            "/${library.dropboxPath.trim('/')}/${book.path.trim('/')}/$fileName".replace("//", "/")
        }
    }

    private fun contentUriFor(format: BookFormat): String? {
        val formatKey = format.format.uppercase()
        downloadedByFormat[formatKey]?.let { return it.uri }
        val library = _state.value.library ?: return null
        val book = _state.value.book ?: return null
        val mime = mimeTypeFor(format.format)
        val uri = DropboxFileProvider.createUri(
            authority = container.appContext.packageName,
            dropboxPath = fullDropboxPath(library, book, format),
            fileName = format.fileName,
            format = format.format,
            mimeType = mime,
            sharedLinkUrl = library.sharedLinkUrl
        )
        return uri.toString()
    }

    private fun mimeTypeFor(format: String): String {
        val ext = format.lowercase()
        return when (ext) {
            "epub" -> "application/epub+zip"
            "mobi", "azw3" -> "application/x-mobipocket-ebook"
            "pdf" -> "application/pdf"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }

    private fun emit(event: BookDetailsEvent) {
        _events.tryEmit(event)
    }
}
