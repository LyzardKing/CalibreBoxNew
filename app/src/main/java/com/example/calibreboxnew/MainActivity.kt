package com.example.calibreboxnew

import com.example.calibreboxnew.cache.CacheCleanupWorker
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.dropbox.core.android.Auth
import com.example.calibreboxnew.cache.CoverCacheHelper
import com.example.calibreboxnew.cache.CoverCacheWorker
import com.example.calibreboxnew.db.DatabaseHelper
import com.example.calibreboxnew.db.GetAllBookDetails
import com.example.calibreboxnew.dropbox.DropboxHelper
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.model.SortOrder
import com.example.calibreboxnew.opds.OpdsBook
import com.example.calibreboxnew.opds.OpdsCatalogRepository
import com.example.calibreboxnew.ui.library.AddLibraryDialog
import com.example.calibreboxnew.ui.book.BookDetailsPage
import com.example.calibreboxnew.ui.book.OpdsBookDetailsPage
import com.example.calibreboxnew.ui.library.OpdsBookGridScreen
import com.example.calibreboxnew.ui.browser.FileBrowser
import com.example.calibreboxnew.ui.library.LibraryManagementSheet
import com.example.calibreboxnew.ui.SearchBar
import com.example.calibreboxnew.ui.SettingsScreen
import com.example.calibreboxnew.ui.settings.ThemeMode
import com.example.calibreboxnew.ui.settings.ThemeSettings
import androidx.compose.foundation.isSystemInDarkTheme
import com.example.calibreboxnew.ui.theme.CalibreBoxNewTheme
import com.example.calibreboxnew.utils.normalizeForSearch
import com.example.calibreboxnew.utils.matchesBookSearch
import com.example.calibreboxnew.utils.mergeBookSearchFilter
import com.example.calibreboxnew.utils.removeBookSearchFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

private suspend fun loadLibraryCover(
    context: Context,
    libraryId: String,
    calibreLibraryPath: String,
    sharedLinkUrl: String?,
    book: GetAllBookDetails,
    isBackground: Boolean = false
): Bitmap? = CoverCacheHelper.getOrLoadCover(
    context = context,
    libraryId = libraryId,
    bookId = book.id,
    isBackground = isBackground
) {
    val coverPath = if (sharedLinkUrl != null) {
        "${book.path}/cover.jpg"
    } else {
        "/${calibreLibraryPath.trim('/')}/${book.path}/cover.jpg".replace("//", "/")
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

private fun calibreLanguageName(code: String): String {
    val displayName = java.util.Locale.forLanguageTag(code)
        .getDisplayLanguage(java.util.Locale.ENGLISH)
    return displayName.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) } ?: code
}

private fun calibreFormats(formatsAndFiles: String?): List<String> =
    formatsAndFiles.orEmpty()
        .split("|||SEP|||")
        .mapNotNull { it.substringBefore(':').takeIf(String::isNotBlank) }

private fun calibreLanguages(codes: String?): List<String> =
    codes.orEmpty()
        .split(',')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .flatMap { listOf(it, calibreLanguageName(it)) }
        .distinct()

private fun sortAndFilterBooks(
    books: List<GetAllBookDetails>,
    sortOrder: SortOrder,
    searchQuery: String
): List<GetAllBookDetails> {
    val sorted = when (sortOrder) {
        SortOrder.TITLE -> books.sortedBy { it.title.normalizeForSearch() }
        SortOrder.AUTHOR -> books.sortedWith(
            compareBy(nullsLast()) { it.authors?.normalizeForSearch() }
        )
        SortOrder.RECENTLY_ADDED -> books.sortedByDescending { it.id }
    }
    return sorted.filter { book ->
        matchesBookSearch(
            query = searchQuery,
            title = book.title,
            authors = book.authors.orEmpty(),
            description = book.comment,
            languages = calibreLanguages(book.languages),
            formats = calibreFormats(book.formatsAndFiles)
        )
    }
}

private fun OpdsBook.searchLanguages(): List<String> =
    metadata.entries
        .filter { it.key.contains("language", ignoreCase = true) }
        .flatMap { it.value }
        .flatMap { listOf(it, calibreLanguageName(it)) }

private fun OpdsBook.searchFormats(): List<String> =
    acquisitions.flatMap { link ->
        val mime = link.type?.substringBefore(';')?.substringAfterLast('/')?.takeIf(String::isNotBlank)
        val extension = link.href.substringBefore('?').substringAfterLast('/').substringAfterLast('.')
            .takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
        listOfNotNull(link.title, mime, extension)
    }.distinct()

class MainActivity : ComponentActivity() {

    private var resumeCounter by mutableIntStateOf(0)
    private var themeMode by mutableStateOf(ThemeMode.SYSTEM)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        themeMode = ThemeSettings.getMode(this)
        enableEdgeToEdge()
        scheduleCacheCleanup()
        setContent {
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkTheme }
                )
                onDispose {}
            }
            CalibreBoxNewTheme(darkTheme = darkTheme) {
                MainScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Check for newly obtained credential after OAuth flow
        val newCredential = Auth.getDbxCredential()
        if (newCredential != null) {
            DropboxHelper.saveCredential(this, newCredential)
            DropboxHelper.init(newCredential)
            Log.d("MainActivity", "New Dropbox credential received and saved (refresh token enabled).")
        } else if (DropboxHelper.getClient() == null) {
            // Try to initialize from saved credential
            DropboxHelper.initFromSavedCredential(this)
        }
        resumeCounter++
    }

    fun scheduleCacheCleanup() {
        val cleanupRequest = PeriodicWorkRequestBuilder<CacheCleanupWorker>(
            24, TimeUnit.HOURS // Run once a day
        ).build()

        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            "CacheCleanup",
            ExistingPeriodicWorkPolicy.KEEP, // Keep the existing schedule if already set
            cleanupRequest
        )
    }

    private fun loginToDropbox() {
        DropboxHelper.login(this)
    }

    private fun logout(context: Context, onLogoutComplete: () -> Unit) {
        DropboxHelper.logout(context)
        val dropboxLibraries = SettingsHelper.getLibraries(context)
            .filter { it.sourceType == LibrarySourceType.DROPBOX }
        dropboxLibraries.forEach { library ->
            SettingsHelper.removeLibrary(context, library.id)
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                dropboxLibraries.forEach { library ->
                    DatabaseHelper.clearDatabase(context, libraryId = library.id)
                    CoverCacheHelper.clearCache(context, libraryId = library.id)
                }
            }
            onLogoutComplete()
        }
    }

    @Composable
    fun MainScreen() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

        var isLoggedIn by remember(resumeCounter) { mutableStateOf(DropboxHelper.getClient() != null) }
        
        // Multi-library support
        var libraries by remember { mutableStateOf(SettingsHelper.getLibraries(context)) }
        var currentLibrary by remember { mutableStateOf(SettingsHelper.getCurrentLibrary(context)) }
        
        // Derive path directly from currentLibrary
        val calibreLibraryPath = currentLibrary?.dropboxPath
            ?.takeIf { currentLibrary?.sourceType == LibrarySourceType.DROPBOX }

        // Dialog states
        var showAddLibraryDialog by remember { mutableStateOf(false) }
        var showLibraryManagement by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var selectedDropboxBook by remember { mutableStateOf<GetAllBookDetails?>(null) }
        var selectedOpdsBook by remember { mutableStateOf<OpdsBook?>(null) }
        val dropboxGridState = remember(currentLibrary?.id) { LazyGridState() }
        val opdsGridState = remember(currentLibrary?.id) { LazyGridState() }
        val showingBookDetails = selectedDropboxBook != null || selectedOpdsBook != null

        fun dismissOverlaysAndLoginToDropbox() {
            showAddLibraryDialog = false
            showLibraryManagement = false
            scope.launch {
                withFrameNanos { }
                loginToDropbox()
            }
        }

        fun navigateBackFromBook() {
            selectedDropboxBook = null
            selectedOpdsBook = null
        }

        BackHandler(enabled = showingBookDetails, onBack = ::navigateBackFromBook)

        LaunchedEffect(currentLibrary?.id) {
            navigateBackFromBook()
        }

        var isRefreshing by remember { mutableStateOf(false) }
        var libraryError by remember { mutableStateOf<String?>(null) }
        var allBooks by remember { mutableStateOf<List<GetAllBookDetails>>(emptyList()) }
        var opdsBooks by remember { mutableStateOf<List<OpdsBook>>(emptyList()) }
        var opdsCanLoadMore by remember { mutableStateOf(false) }
        var opdsLoadingMore by remember { mutableStateOf(false) }
        var opdsLocalSearchOnly by remember { mutableStateOf(false) }
        var refreshTrigger by remember { mutableIntStateOf(0) }
        var searchQuery by remember { mutableStateOf("") }
        val opdsRepository = remember(currentLibrary?.id) {
            currentLibrary?.let { OpdsCatalogRepository(context, it.id) }
        }

        DisposableEffect(opdsRepository) {
            onDispose { opdsRepository?.close() }
        }
        
        // Load books when library changes or refresh is triggered
        LaunchedEffect(currentLibrary?.id, calibreLibraryPath, refreshTrigger) {
            val replaceCoverCacheWork = isRefreshing
            // Clear books immediately when library changes
            allBooks = emptyList()
            
            if (currentLibrary?.sourceType == LibrarySourceType.DROPBOX && calibreLibraryPath != null) {
                try {
                    libraryError = null
                    if (isRefreshing) {
                        DatabaseHelper.reDownloadDatabase(context,
                            calibreLibraryPath, currentLibrary?.sharedLinkUrl, libraryId = currentLibrary?.id ?: "default")
                        isRefreshing = false
                    }
                    DatabaseHelper.init(context,
                        calibreLibraryPath, sharedLinkUrl = currentLibrary?.sharedLinkUrl, libraryId = currentLibrary?.id ?: "default")
                    val books = withContext(Dispatchers.IO) {
                        DatabaseHelper.getBooks()
                    }
                    allBooks = books
                    if (books.isNotEmpty()) {
                        currentLibrary?.let { library ->
                            val cacheWorkRequest =
                                OneTimeWorkRequestBuilder<CoverCacheWorker>()
                                    .setInputData(workDataOf("libraryId" to library.id))
                                    .build()
                            WorkManager.getInstance(context).enqueueUniqueWork(
                                "cover-cache-${library.id}",
                                if (replaceCoverCacheWork) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                                cacheWorkRequest
                            )
                        }
                    }
                } catch (e: Exception) {
                    Log.e("MainScreen", "Error loading books", e)
                    libraryError = e.message ?: "Failed to load library"
                    allBooks = emptyList()
                    isRefreshing = false
                }
            } else {
                allBooks = emptyList()
                if (currentLibrary?.sourceType != LibrarySourceType.OPDS) {
                    libraryError = null
                    isRefreshing = false
                }
            }
        }

        LaunchedEffect(opdsRepository, currentLibrary?.opdsUrl, refreshTrigger, searchQuery) {
            val library = currentLibrary
            if (library?.sourceType != LibrarySourceType.OPDS) {
                opdsBooks = emptyList()
                opdsCanLoadMore = false
                return@LaunchedEffect
            }

            val catalogUrl = library.opdsUrl
            if (catalogUrl.isNullOrBlank()) {
                opdsBooks = emptyList()
                libraryError = "OPDS catalog URL is missing"
                isRefreshing = false
                return@LaunchedEffect
            }

            val repository = opdsRepository ?: return@LaunchedEffect
            isRefreshing = true
            opdsBooks = emptyList()
            opdsCanLoadMore = false
            opdsLoadingMore = false
            libraryError = null
            try {
                delay(300.milliseconds)
                val result = repository.startBrowse(catalogUrl, searchQuery)
                opdsBooks = result.books
                opdsCanLoadMore = result.hasMore
                opdsLocalSearchOnly = result.localSearchOnly
                libraryError = result.errorMessage
            } finally {
                isRefreshing = false
            }
        }

        var sortOrder by remember { mutableStateOf(SortOrder.RECENTLY_ADDED) }

        val filteredBooks by produceState(
            initialValue = emptyList(),
            sortOrder,
            allBooks,
            searchQuery
        ) {
            value = withContext(Dispatchers.Default) {
                sortAndFilterBooks(allBooks, sortOrder, searchQuery)
            }
        }

        val sortedOpdsBooks = remember(sortOrder, opdsBooks) {
            when (sortOrder) {
                SortOrder.TITLE -> opdsBooks.sortedBy { it.title.normalizeForSearch() }
                SortOrder.AUTHOR -> opdsBooks.sortedBy {
                    it.authors.firstOrNull()?.normalizeForSearch().orEmpty()
                }
                SortOrder.RECENTLY_ADDED -> opdsBooks
            }
        }

        val filteredOpdsBooks = remember(searchQuery, sortedOpdsBooks, opdsLocalSearchOnly) {
            if (!opdsLocalSearchOnly) sortedOpdsBooks
            else sortedOpdsBooks.filter { book ->
                matchesBookSearch(
                    query = searchQuery,
                    title = book.title,
                    authors = book.authors.joinToString(" "),
                    description = book.description,
                    languages = book.searchLanguages(),
                    formats = book.searchFormats()
                )
            }
        }


        // --- SIDEBAR DEFINITION ---
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.width(280.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(16.dp)
                    ) {
                        // 1. Logo Section
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 16.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.LibraryBooks,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "CalibreBox",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 2. Separator
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        // 3. Library Selection
                        if (libraries.isNotEmpty()) {
                            Text(
                                "Libraries",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                            
                            libraries.forEach { library ->
                                val isSelected = library.id == currentLibrary?.id
                                NavigationDrawerItem(
                                    label = { 
                                        Text(
                                            library.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        ) 
                                    },
                                    selected = isSelected,
                                    icon = { 
                                        Icon(
                                            Icons.Default.Book, 
                                            contentDescription = null
                                        ) 
                                    },
                                    badge = if (library.isDefault) {
                                        { Text("Default", style = MaterialTheme.typography.labelSmall) }
                                    } else null,
                                    onClick = {
                                        currentLibrary = library
                                        showSettings = false
                                        SettingsHelper.setCurrentLibraryId(context, library.id)
                                        scope.launch { drawerState.close() }
                                    }
                                )
                            }
                            
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        }

                        // 4. Sort Button
                        var showSortMenu by remember { mutableStateOf(false) }

                        Box {
                            NavigationDrawerItem(
                                label = { Text("Sort Books") },
                                selected = false,
                                icon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null) },
                                onClick = { showSortMenu = true }
                            )

                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Title") },
                                    onClick = {
                                        sortOrder = SortOrder.TITLE
                                        showSortMenu = false
                                        scope.launch { drawerState.close() }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Author") },
                                    onClick = {
                                        sortOrder = SortOrder.AUTHOR
                                        showSortMenu = false
                                        scope.launch { drawerState.close() }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Recently Added") },
                                    onClick = {
                                        sortOrder = SortOrder.RECENTLY_ADDED
                                        showSortMenu = false
                                        scope.launch { drawerState.close() }
                                    }
                                )
                            }
                        }

                        var authorFilterExpanded by remember { mutableStateOf(false) }

                        Box {
                            NavigationDrawerItem(
                                label = { Text("Filter by Author") },
                                selected = false,
                                icon = { Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null) },
                                onClick = { authorFilterExpanded = true }
                            )

                            val authors = remember(allBooks, opdsBooks, currentLibrary?.sourceType) {
                                if (currentLibrary?.sourceType == LibrarySourceType.OPDS) {
                                    opdsBooks.flatMap { it.authors }
                                } else {
                                    allBooks.flatMap { it.authors.orEmpty().split(',') }
                                }.map(String::trim).filter(String::isNotEmpty).distinct().sorted()
                            }

                            DropdownMenu(
                                expanded = authorFilterExpanded,
                                onDismissRequest = { authorFilterExpanded = false },
                                modifier = Modifier.heightIn(max = 400.dp)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("All Authors") },
                                    onClick = {
                                        searchQuery = removeBookSearchFilter(searchQuery, "author")
                                        authorFilterExpanded = false
                                        scope.launch { drawerState.close() }
                                    }
                                )
                                authors.forEach { author ->
                                    DropdownMenuItem(
                                        text = { Text(author) },
                                        onClick = {
                                            searchQuery = mergeBookSearchFilter(searchQuery, "author", author)
                                            authorFilterExpanded = false
                                            scope.launch { drawerState.close() }
                                        }
                                    )
                                }
                            }
                        }

                        var languageFilterExpanded by remember { mutableStateOf(false) }

                        Box {
                            NavigationDrawerItem(
                                label = { Text("Filter by Language") },
                                selected = false,
                                icon = { Icon(Icons.Default.Book, contentDescription = null) },
                                onClick = { languageFilterExpanded = true }
                            )

                            val languages = remember(allBooks, opdsBooks, currentLibrary?.sourceType) {
                                if (currentLibrary?.sourceType == LibrarySourceType.OPDS) {
                                    opdsBooks.flatMap { it.searchLanguages() }
                                } else {
                                    allBooks.flatMap { calibreLanguages(it.languages) }
                                }.map(::calibreLanguageName).distinct().sortedBy(String::normalizeForSearch)
                            }

                            DropdownMenu(
                                expanded = languageFilterExpanded,
                                onDismissRequest = { languageFilterExpanded = false },
                                modifier = Modifier.heightIn(max = 400.dp)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("All Languages") },
                                    onClick = {
                                        searchQuery = removeBookSearchFilter(searchQuery, "lang")
                                        languageFilterExpanded = false
                                        scope.launch { drawerState.close() }
                                    }
                                )
                                languages.forEach { language ->
                                    DropdownMenuItem(
                                        text = { Text(language) },
                                        onClick = {
                                            searchQuery = mergeBookSearchFilter(searchQuery, "lang", language)
                                            languageFilterExpanded = false
                                            scope.launch { drawerState.close() }
                                        }
                                    )
                                }
                            }
                        }

                        var formatFilterExpanded by remember { mutableStateOf(false) }

                        Box {
                            NavigationDrawerItem(
                                label = { Text("Filter by Format") },
                                selected = false,
                                icon = { Icon(Icons.Default.Book, contentDescription = null) },
                                onClick = { formatFilterExpanded = true }
                            )

                            val formats = remember(allBooks, opdsBooks, currentLibrary?.sourceType) {
                                if (currentLibrary?.sourceType == LibrarySourceType.OPDS) {
                                    opdsBooks.flatMap { it.searchFormats() }
                                } else {
                                    allBooks.flatMap { calibreFormats(it.formatsAndFiles) }
                                }.distinct().sortedBy(String::normalizeForSearch)
                            }

                            DropdownMenu(
                                expanded = formatFilterExpanded,
                                onDismissRequest = { formatFilterExpanded = false },
                                modifier = Modifier.heightIn(max = 400.dp)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("All Formats") },
                                    onClick = {
                                        searchQuery = removeBookSearchFilter(searchQuery, "format")
                                        formatFilterExpanded = false
                                        scope.launch { drawerState.close() }
                                    }
                                )
                                formats.forEach { format ->
                                    DropdownMenuItem(
                                        text = { Text(format.uppercase()) },
                                        onClick = {
                                            searchQuery = mergeBookSearchFilter(searchQuery, "format", format)
                                            formatFilterExpanded = false
                                            scope.launch { drawerState.close() }
                                        }
                                    )
                                }
                            }
                        }

                        // Push remaining content to bottom
                        Spacer(modifier = Modifier.weight(1f))
                        
                        // Manage Libraries Button
                        if (libraries.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { 
                                    showLibraryManagement = true
                                    scope.launch { drawerState.close() }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    Icons.Default.Menu,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Manage Libraries")
                            }
                        }

                        NavigationDrawerItem(
                            label = { Text("Settings") },
                            selected = showSettings,
                            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                            onClick = {
                                showSettings = true
                                scope.launch { drawerState.close() }
                            }
                        )

                        Spacer(Modifier.height(8.dp))

                        // Dropbox sign-in is irrelevant while browsing an OPDS library
                        if (isLoggedIn || currentLibrary?.sourceType != LibrarySourceType.OPDS) {
                            NavigationDrawerItem(
                                label = { Text(if (isLoggedIn) "Logout" else "Sign in to Dropbox") },
                                selected = false,
                                icon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null) },
                                onClick = {
                                    if (isLoggedIn) {
                                        logout(context) {
                                            isLoggedIn = false
                                            libraries = SettingsHelper.getLibraries(context)
                                            currentLibrary = SettingsHelper.getCurrentLibrary(context)
                                            showSettings = false
                                            resumeCounter++
                                        }
                                    } else {
                                        loginToDropbox()
                                    }
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }
                }
            }
        ) {
            // Add Library Dialog
            if (showAddLibraryDialog) {
                AddLibraryDialog(
                    isDropboxLoggedIn = isLoggedIn,
                    onDropboxLogin = ::dismissOverlaysAndLoginToDropbox,
                    onDismiss = { showAddLibraryDialog = false },
                    onLibraryAdded = { library ->
                        val success = SettingsHelper.addLibrary(context, library)
                        if (success) {
                            libraries = SettingsHelper.getLibraries(context)
                            SettingsHelper.setCurrentLibraryId(context, library.id)
                            currentLibrary = SettingsHelper.getCurrentLibrary(context) ?: library
                        }
                        showAddLibraryDialog = false
                    }
                )
            }
            
            // Library Management Sheet
            if (showLibraryManagement) {
                LibraryManagementSheet(
                    isDropboxLoggedIn = isLoggedIn,
                    onDropboxLogin = ::dismissOverlaysAndLoginToDropbox,
                    onDismiss = { showLibraryManagement = false },
                    onLibrariesChanged = {
                        libraries = SettingsHelper.getLibraries(context)
                        currentLibrary = SettingsHelper.getCurrentLibrary(context)
                    }
                )
            }
            
            // --- MAIN CONTENT AREA ---
            Scaffold(
                topBar = {
                    CenterAlignedTopAppBar(
                        title = {
                            if (showingBookDetails) {
                                Text("Book details")
                            } else if (showSettings) {
                                Text("Settings")
                            } else {
                                SearchBar(query = searchQuery, onQueryChange = { searchQuery = it })
                            }
                        },
                        navigationIcon = {
                            if (showingBookDetails) {
                                IconButton(onClick = ::navigateBackFromBook) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back"
                                    )
                                }
                            } else {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Menu")
                                }
                            }
                        }
                    )
                },
                snackbarHost = {
                    // Show error message if library fails to load
                    libraryError?.let { error ->
                        Snackbar(
                            modifier = Modifier.padding(16.dp),
                            action = {
                                TextButton(onClick = { libraryError = null }) {
                                    Text("Dismiss")
                                }
                            }
                        ) {
                            Text(error)
                        }
                    }
                }
            ) { innerPadding ->
                if (showingBookDetails) {
                    selectedDropboxBook?.let { book ->
                        currentLibrary?.let { library ->
                            BookDetailsPage(
                                book = book,
                                library = library,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                    }
                    selectedOpdsBook?.let { book ->
                        OpdsBookDetailsPage(
                            book = book,
                            modifier = Modifier.padding(innerPadding)
                        )
                    }
                } else if (showSettings) {
                    SettingsScreen(
                        themeMode = themeMode,
                        onThemeModeChange = {
                            themeMode = it
                            ThemeSettings.setMode(this@MainActivity, it)
                        },
                        modifier = Modifier
                            .padding(innerPadding)
                            .fillMaxSize()
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .padding(innerPadding)
                            .fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (currentLibrary?.sourceType == LibrarySourceType.OPDS) {
                            OpdsBookGridScreen(
                                libraryId = currentLibrary?.id.orEmpty(),
                                books = filteredOpdsBooks,
                                gridState = opdsGridState,
                                isRefreshing = isRefreshing,
                                canLoadMore = opdsCanLoadMore,
                                isLoadingMore = opdsLoadingMore,
                                onLoadMore = {
                                    if (opdsRepository != null && opdsCanLoadMore && !opdsLoadingMore) {
                                        scope.launch {
                                            opdsLoadingMore = true
                                            try {
                                                val result = opdsRepository.fetchMore()
                                                opdsBooks = opdsBooks + result.books
                                                opdsCanLoadMore = result.hasMore
                                                libraryError = result.errorMessage
                                            } finally {
                                                opdsLoadingMore = false
                                            }
                                        }
                                    }
                                },
                                onLoadDetails = { book ->
                                    opdsRepository?.loadDetails(book) ?: book
                                },
                                onBookSelected = { selectedOpdsBook = it },
                                onError = { libraryError = it },
                                onRefresh = {
                                    isRefreshing = true
                                    refreshTrigger++
                                }
                            )
                        } else if (calibreLibraryPath == null) {
                            if (isLoggedIn) {
                                FileBrowser(onFolderSelected = { path ->
                                    // Create a default library from the selected path
                                    val newLibrary = Library(
                                        id = java.util.UUID.randomUUID().toString(),
                                        name = "My Library",
                                        dropboxPath = path,
                                        isDefault = true
                                    )
                                    SettingsHelper.addLibrary(context, newLibrary)
                                    SettingsHelper.setCurrentLibraryId(context, newLibrary.id)
                                    // Refresh the library list
                                    libraries = SettingsHelper.getLibraries(context)
                                    currentLibrary = SettingsHelper.getCurrentLibrary(context)
                                    showSettings = false
                                })
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "Add a Dropbox or OPDS library to get started, or sign in to Dropbox to browse folders.",
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    Spacer(Modifier.height(16.dp))
                                    Button(onClick = { showAddLibraryDialog = true }) {
                                        Text("Add Library")
                                    }
                                }
                            }
                        } else {
                            if (allBooks.isEmpty() && !isRefreshing) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            } else {
                                BookGridScreen(
                                    books = filteredBooks,
                                    calibreLibraryPath = calibreLibraryPath,
                                    currentLibrary = currentLibrary,
                                    isRefreshing = isRefreshing,
                                    gridState = dropboxGridState,
                                    onBookSelected = { selectedDropboxBook = it },
                                    onRefresh = {
                                        isRefreshing = true
                                        refreshTrigger++
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun BookGridScreen(
        books: List<GetAllBookDetails>,
        calibreLibraryPath: String,
        currentLibrary: Library?,
        isRefreshing: Boolean,
        gridState: LazyGridState,
        onBookSelected: (GetAllBookDetails) -> Unit,
        onRefresh: () -> Unit
    ) {
        val context = LocalContext.current

        if (books.isEmpty() && !isRefreshing) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text("No books found matching your search.")
            }
            return
        }

        LaunchedEffect(
            gridState,
            books,
            currentLibrary?.id,
            currentLibrary?.sharedLinkUrl,
            calibreLibraryPath
        ) {
            snapshotFlow {
                val visibleItems = gridState.layoutInfo.visibleItemsInfo
                val lastVisibleIndex = visibleItems.maxOfOrNull { it.index } ?: -1
                val columnCount = visibleItems.maxOfOrNull { it.column + 1 } ?: 1
                lastVisibleIndex to columnCount
            }.distinctUntilChanged().collectLatest { [lastVisibleIndex, columnCount] ->
                val library = currentLibrary ?: return@collectLatest
                val firstPrefetchIndex = lastVisibleIndex + 1
                val lastPrefetchIndex =
                    (lastVisibleIndex + columnCount * 2).coerceAtMost(books.lastIndex)
                for (index in firstPrefetchIndex..lastPrefetchIndex) {
                    val book = books[index]
                    if (book.has_cover == true) {
                        loadLibraryCover(
                            context,
                            library.id,
                            calibreLibraryPath,
                            library.sharedLinkUrl,
                            book
                        )
                    }
                }
            }
        }

        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh
        ) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 120.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(books, key = { "${currentLibrary?.id ?: "default"}_${it.id}" }) { book ->
                    BookCoverItem(
                        book = book,
                        libraryId = currentLibrary?.id ?: "default",
                        calibreLibraryPath = calibreLibraryPath,
                        sharedLinkUrl = currentLibrary?.sharedLinkUrl,
                        onBookClicked = onBookSelected
                    )
                }
            }
        }

    }

    @Composable
    fun BookCoverItem(
        book: GetAllBookDetails,
        libraryId: String,
        calibreLibraryPath: String,
        sharedLinkUrl: String?,
        onBookClicked: (GetAllBookDetails) -> Unit
    ) {
        var imageBitmap by remember(libraryId, calibreLibraryPath, sharedLinkUrl, book.id) { mutableStateOf<ImageBitmap?>(null) }
        val context = LocalContext.current

        LaunchedEffect(libraryId, calibreLibraryPath, sharedLinkUrl, book.id) {
            if (book.has_cover == true) {
                try {
                    val cover = loadLibraryCover(
                        context,
                        libraryId,
                        calibreLibraryPath,
                        sharedLinkUrl,
                        book
                    )
                    if (isActive) {
                        imageBitmap = cover?.asImageBitmap()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("BookCoverItem", "Failed to load cover for book ${book.id}", e)
                }
            } else {
                imageBitmap = null
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onBookClicked(book) }
                .padding(vertical = 4.dp)
        ) {
            Card(
                modifier = Modifier
                    .width(120.dp)
                    .height(180.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (imageBitmap != null) {
                        Image(
                            bitmap = imageBitmap!!,
                            contentDescription = book.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(Icons.Default.Book, contentDescription = null, modifier = Modifier.size(48.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = book.title,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
