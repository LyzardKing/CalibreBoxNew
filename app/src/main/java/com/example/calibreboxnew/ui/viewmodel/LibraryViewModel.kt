package com.example.calibreboxnew.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.calibreboxnew.AppContainer
import com.example.calibreboxnew.data.auth.DropboxAuthState
import com.example.calibreboxnew.data.library.CalibreLibraryRepository
import com.example.calibreboxnew.model.BookListItem
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.model.SortOrder
import com.example.calibreboxnew.opds.OpdsBook
import com.example.calibreboxnew.utils.calibreLanguageName
import com.example.calibreboxnew.utils.filterOpdsBooksLocally
import com.example.calibreboxnew.utils.normalizeForSearch
import com.example.calibreboxnew.utils.searchFormats
import com.example.calibreboxnew.utils.searchLanguages
import com.example.calibreboxnew.utils.sortAndFilterBooks
import com.example.calibreboxnew.utils.sortOpdsBooks
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FilterOptions(
    val authors: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val formats: List<String> = emptyList()
)

data class LibraryUiState(
    val library: Library? = null,
    val libraries: List<Library> = emptyList(),
    val books: List<BookListItem> = emptyList(),
    val opdsBooks: List<OpdsBook> = emptyList(),
    val filterOptions: FilterOptions = FilterOptions(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val hasData: Boolean = false,
    val isOffline: Boolean = false,
    val errorMessage: String? = null,
    val searchQuery: String = "",
    val sortOrder: SortOrder = SortOrder.RECENTLY_ADDED,
    val opdsCanLoadMore: Boolean = false,
    val opdsLoadingMore: Boolean = false,
    val opdsLocalSearchOnly: Boolean = false,
    val authState: DropboxAuthState = DropboxAuthState.Loading
)

class LibraryViewModel(private val container: AppContainer) : ViewModel() {

    private val settings = container.settingsRepository
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private var rawDropboxBooks: List<BookListItem> = emptyList()
    private var rawOpdsBooks: List<OpdsBook> = emptyList()
    private var observedDropboxRepo: CalibreLibraryRepository? = null
    private var observedOpdsLibraryId: String? = null
    private var booksCollectionJob: Job? = null
    private var opdsJob: Job? = null
    private var opdsMoreJob: Job? = null
    private var querySaveJob: Job? = null
    private var scheduledSyncAt: Long = -1L
    private var networkOnline = container.networkMonitor.isCurrentlyOnline()

    init {
        viewModelScope.launch {
            settings.libraries.collect { libraries ->
                _state.update { it.copy(libraries = libraries) }
            }
        }
        viewModelScope.launch {
            settings.sortOrder.collect { sortOrder ->
                _state.update { it.copy(sortOrder = sortOrder) }
                applyFilters()
            }
        }
        viewModelScope.launch {
            container.networkMonitor.isOnline.collect { online ->
                val wasOnline = networkOnline
                networkOnline = online
                _state.update { it.copy(isOffline = !online) }
                if (online && !wasOnline) {
                    val library = _state.value.library ?: return@collect
                    if (_state.value.hasData) return@collect
                    when (library.sourceType) {
                        LibrarySourceType.DROPBOX -> loadDropbox(library)
                        LibrarySourceType.OPDS -> loadOpds(library, _state.value.searchQuery)
                    }
                }
            }
        }
        viewModelScope.launch {
            container.dropboxSession.authState.collect { auth ->
                val previous = _state.value.authState
                _state.update { it.copy(authState = auth) }
                if (auth == DropboxAuthState.SignedIn && previous != DropboxAuthState.SignedIn) {
                    _state.value.library
                        ?.takeIf { it.sourceType == LibrarySourceType.DROPBOX }
                        ?.let { loadDropbox(it) }
                }
            }
        }
        viewModelScope.launch {
            settings.currentLibrary.collect { library ->
                onCurrentLibrary(library)
            }
        }
    }

    private suspend fun onCurrentLibrary(library: Library?) {
        val previous = _state.value.library
        val libraryChanged = previous?.id != library?.id
        _state.update {
            it.copy(
                library = library,
                errorMessage = if (libraryChanged) null else it.errorMessage
            )
        }
        if (library == null) {
            booksCollectionJob?.cancel()
            opdsJob?.cancel()
            opdsMoreJob?.cancel()
            observedDropboxRepo = null
            observedOpdsLibraryId = null
            rawDropboxBooks = emptyList()
            rawOpdsBooks = emptyList()
            _state.update { it.copy(books = emptyList(), opdsBooks = emptyList(), isLoading = false, isRefreshing = false) }
            return
        }
        if (libraryChanged) {
            booksCollectionJob?.cancel()
            opdsJob?.cancel()
            opdsMoreJob?.cancel()
            observedDropboxRepo = null
            observedOpdsLibraryId = null
            rawDropboxBooks = emptyList()
            rawOpdsBooks = emptyList()
            val savedQuery = settings.getSearchQuery(library.id)
            _state.update {
                it.copy(
                    searchQuery = savedQuery,
                    books = emptyList(),
                    opdsBooks = emptyList(),
                    filterOptions = FilterOptions(),
                    hasData = false,
                    isLoading = true,
                    isRefreshing = false,
                    opdsCanLoadMore = false,
                    opdsLoadingMore = false,
                    opdsLocalSearchOnly = false
                )
            }
        }
        when (library.sourceType) {
            LibrarySourceType.DROPBOX -> loadDropbox(library)
            LibrarySourceType.OPDS -> loadOpds(library, _state.value.searchQuery)
        }
    }

    private fun loadDropbox(library: Library) {
        val repo = container.calibreRepository(library.id)
        if (observedDropboxRepo !== repo) {
            observedDropboxRepo = repo
            scheduledSyncAt = -1L
            booksCollectionJob?.cancel()
            booksCollectionJob = viewModelScope.launch {
                combine(repo.books, repo.syncState) { books, sync -> books to sync }
                    .collect { (books, sync) ->
                        rawDropboxBooks = books
                        _state.update {
                            it.copy(
                                hasData = sync.hasData,
                                isRefreshing = sync.isSyncing,
                                isLoading = !sync.hasData && (sync.isSyncing || sync.errorMessage == null),
                                errorMessage = sync.errorMessage
                            )
                        }
                        applyFilters()
                        if (sync.hasData && !sync.isSyncing && books.isNotEmpty()) {
                            if (sync.lastSyncedAt != scheduledSyncAt) {
                                scheduledSyncAt = sync.lastSyncedAt ?: 0L
                                container.enqueueCoverCache(library.id)
                            }
                        }
                    }
            }
        }
        if (_state.value.authState == DropboxAuthState.SignedIn) {
            viewModelScope.launch {
                repo.sync(library)
            }
        } else {
            _state.update { it.copy(isLoading = false, isRefreshing = false) }
        }
    }

    private fun loadOpds(
        library: Library,
        query: String,
        debounce: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val catalogUrl = library.opdsUrl
        if (observedOpdsLibraryId != library.id) {
            observedOpdsLibraryId = library.id
            rawOpdsBooks = emptyList()
        }
        opdsJob?.cancel()
        opdsMoreJob?.cancel()
        if (catalogUrl.isNullOrBlank()) {
            _state.update {
                it.copy(
                    opdsBooks = emptyList(),
                    errorMessage = "OPDS catalog URL is missing",
                    isRefreshing = false,
                    isLoading = false
                )
            }
            return
        }
        val repository = container.opdsRepository(library.id)
        opdsJob = viewModelScope.launch {
            if (debounce) delay(300)
            _state.update { it.copy(isRefreshing = true, errorMessage = null) }

            if (!forceRefresh) {
                val cached = repository.cachedBrowse(catalogUrl, query)
                if (cached != null && _state.value.opdsBooks.isEmpty()) {
                    rawOpdsBooks = cached.books
                    _state.update {
                        it.copy(
                            hasData = true,
                            opdsLocalSearchOnly = cached.localSearchOnly,
                            opdsCanLoadMore = cached.hasMore,
                            isLoading = false
                        )
                    }
                    applyFilters()
                }
            }

            if (!networkOnline) {
                val cached = repository.cachedBrowse(catalogUrl, query)
                if (cached != null) {
                    rawOpdsBooks = cached.books
                    _state.update {
                        it.copy(
                            hasData = true,
                            isOffline = true,
                            isRefreshing = false,
                            isLoading = false,
                            opdsLocalSearchOnly = cached.localSearchOnly,
                            opdsCanLoadMore = false
                        )
                    }
                    applyFilters()
                } else {
                    _state.update {
                        it.copy(
                            isOffline = true,
                            isRefreshing = false,
                            isLoading = false,
                            hasData = false,
                            opdsBooks = emptyList(),
                            errorMessage = "You're offline and this catalog has not been cached yet."
                        )
                    }
                }
                return@launch
            }

            try {
                val result = repository.startBrowse(catalogUrl, query)
                rawOpdsBooks = result.books
                val hasBooks = result.books.isNotEmpty()
                _state.update {
                    it.copy(
                        hasData = hasBooks || it.hasData,
                        isLoading = false,
                        isRefreshing = false,
                        opdsCanLoadMore = result.hasMore,
                        opdsLoadingMore = false,
                        opdsLocalSearchOnly = result.localSearchOnly,
                        errorMessage = result.errorMessage
                    )
                }
                applyFilters()
                if (result.errorMessage != null && hasBooks) {
                    // Keep showing cached books; snackbar communicates the refresh issue.
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = e.message ?: "Could not load the OPDS catalog."
                    )
                }
            }
        }
    }

    fun refresh() {
        val library = _state.value.library ?: return
        when (library.sourceType) {
            LibrarySourceType.DROPBOX -> {
                if (_state.value.authState != DropboxAuthState.SignedIn) return
                val repo = container.calibreRepository(library.id)
                _state.update { it.copy(errorMessage = null) }
                viewModelScope.launch {
                    repo.sync(library, forceDownload = true)
                    container.enqueueCoverCache(library.id, replace = true)
                }
            }
            LibrarySourceType.OPDS -> {
                if (!networkOnline) {
                    _state.update {
                        it.copy(errorMessage = if (it.hasData) null else "You're offline and this catalog has not been cached yet.")
                    }
                    return
                }
                rawOpdsBooks = emptyList()
                loadOpds(library, _state.value.searchQuery, forceRefresh = true)
            }
        }
    }

    fun loadMoreOpds() {
        val library = _state.value.library ?: return
        if (library.sourceType != LibrarySourceType.OPDS) return
        val current = _state.value
        if (!current.opdsCanLoadMore || current.opdsLoadingMore) return
        val catalogUrl = library.opdsUrl ?: return
        if (!networkOnline) {
            _state.update { it.copy(errorMessage = "You're offline. Connect to load more books.") }
            return
        }
        val repository = container.opdsRepository(library.id)
        opdsMoreJob?.cancel()
        opdsMoreJob = viewModelScope.launch {
            _state.update { it.copy(opdsLoadingMore = true) }
            try {
                val result = repository.fetchMore()
                val existingIds = rawOpdsBooks.mapTo(mutableSetOf()) { it.id }
                rawOpdsBooks = rawOpdsBooks + result.books.filter { it.id !in existingIds }
                _state.update {
                    it.copy(
                        opdsCanLoadMore = result.hasMore,
                        opdsLoadingMore = false,
                        errorMessage = result.errorMessage
                    )
                }
                applyFilters()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update {
                    it.copy(
                        opdsLoadingMore = false,
                        errorMessage = e.message ?: "Could not load more books."
                    )
                }
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _state.update { it.copy(searchQuery = query) }
        applyFilters()
        val library = _state.value.library
        if (library != null) {
            querySaveJob?.cancel()
            querySaveJob = viewModelScope.launch {
                delay(300)
                settings.setSearchQuery(library.id, query)
            }
            if (library.sourceType == LibrarySourceType.OPDS) {
                rawOpdsBooks = emptyList()
                loadOpds(library, query, debounce = true)
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun setSortOrder(order: SortOrder) {
        viewModelScope.launch {
            settings.setSortOrder(order)
        }
    }

    fun createLibraryFromPath(path: String) {
        viewModelScope.launch {
            val library = Library(
                id = java.util.UUID.randomUUID().toString(),
                name = "My Library",
                dropboxPath = path,
                isDefault = false
            )
            if (settings.addLibrary(library)) {
                settings.setCurrentLibraryId(library.id)
            }
        }
    }

    private fun applyFilters() {
        val current = _state.value
        val library = current.library ?: return
        when (library.sourceType) {
            LibrarySourceType.DROPBOX -> {
                val filtered = sortAndFilterBooks(rawDropboxBooks, current.sortOrder, current.searchQuery)
                val options = FilterOptions(
                    authors = rawDropboxBooks.flatMap { it.authors }
                        .filter(String::isNotBlank)
                        .distinct()
                        .sortedBy(String::normalizeForSearch),
                    languages = rawDropboxBooks.flatMap { it.languages }
                        .map(::calibreLanguageName)
                        .filter(String::isNotBlank)
                        .distinct()
                        .sortedBy(String::normalizeForSearch),
                    formats = rawDropboxBooks.flatMap { it.formats }
                        .distinct()
                        .sortedBy(String::normalizeForSearch)
                )
                _state.update { it.copy(books = filtered, filterOptions = options) }
            }
            LibrarySourceType.OPDS -> {
                val base = if (current.opdsLocalSearchOnly) {
                    filterOpdsBooksLocally(rawOpdsBooks, current.searchQuery)
                } else {
                    rawOpdsBooks
                }
                val sorted = sortOpdsBooks(base, current.sortOrder)
                val options = FilterOptions(
                    authors = rawOpdsBooks.flatMap { it.authors }
                        .filter(String::isNotBlank)
                        .distinct()
                        .sortedBy(String::normalizeForSearch),
                    languages = rawOpdsBooks.flatMap { it.searchLanguages() }
                        .map(::calibreLanguageName)
                        .filter(String::isNotBlank)
                        .distinct()
                        .sortedBy(String::normalizeForSearch),
                    formats = rawOpdsBooks.flatMap { it.searchFormats() }
                        .distinct()
                        .sortedBy(String::normalizeForSearch)
                )
                _state.update { it.copy(opdsBooks = sorted, filterOptions = options) }
            }
        }
    }
}
