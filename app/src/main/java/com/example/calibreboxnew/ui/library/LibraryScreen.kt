package com.example.calibreboxnew.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.calibreboxnew.data.auth.DropboxAuthState
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.model.SortOrder
import com.example.calibreboxnew.ui.SearchBar
import com.example.calibreboxnew.ui.browser.FileBrowser
import com.example.calibreboxnew.ui.viewmodel.AppViewModel
import com.example.calibreboxnew.ui.viewmodel.LibraryViewModel
import com.example.calibreboxnew.utils.mergeBookSearchFilter
import com.example.calibreboxnew.utils.removeBookSearchFilter
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    appViewModel: AppViewModel,
    viewModel: LibraryViewModel,
    onOpenSettings: () -> Unit,
    onOpenLibraries: () -> Unit,
    onOpenBook: (libraryId: String, bookId: Long) -> Unit,
    onOpenOpdsBook: (libraryId: String, bookId: Long) -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val libraries by appViewModel.libraries.collectAsStateWithLifecycle()
    val authState by appViewModel.authState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val currentLibrary = state.library

    fun closeDrawer() {
        scope.launch { drawerState.close() }
    }

    fun signIn() {
        scope.launch {
            drawerState.close()
            withFrameNanos { }
            appViewModel.startDropboxLogin()
        }
    }

    fun applySearchFilter(kind: String, value: String?) {
        val query = if (value == null) {
            removeBookSearchFilter(state.searchQuery, kind)
        } else {
            mergeBookSearchFilter(state.searchQuery, kind, value)
        }
        viewModel.onSearchQueryChange(query)
        closeDrawer()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(16.dp)
                ) {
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

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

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
                                icon = { Icon(Icons.Default.Book, contentDescription = null) },
                                badge = if (library.isDefault) {
                                    { Text("Default", style = MaterialTheme.typography.labelSmall) }
                                } else null,
                                onClick = {
                                    appViewModel.selectLibrary(library.id)
                                    closeDrawer()
                                }
                            )
                        }

                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    }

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
                            SortOrder.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(sortLabel(option)) },
                                    leadingIcon = if (state.sortOrder == option) {
                                        { Icon(Icons.Default.Check, contentDescription = null) }
                                    } else null,
                                    onClick = {
                                        viewModel.setSortOrder(option)
                                        showSortMenu = false
                                        closeDrawer()
                                    }
                                )
                            }
                        }
                    }

                    var authorFilterExpanded by remember { mutableStateOf(false) }
                    Box {
                        NavigationDrawerItem(
                            label = { Text("Filter by Author") },
                            selected = false,
                            icon = {
                                Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null)
                            },
                            onClick = { authorFilterExpanded = true }
                        )
                        DropdownMenu(
                            expanded = authorFilterExpanded,
                            onDismissRequest = { authorFilterExpanded = false },
                            modifier = Modifier.heightIn(max = 400.dp)
                        ) {
                            DropdownMenuItem(
                                text = { Text("All Authors") },
                                onClick = {
                                    applySearchFilter("author", null)
                                    authorFilterExpanded = false
                                }
                            )
                            state.filterOptions.authors.forEach { author ->
                                DropdownMenuItem(
                                    text = { Text(author) },
                                    onClick = {
                                        applySearchFilter("author", author)
                                        authorFilterExpanded = false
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
                        DropdownMenu(
                            expanded = languageFilterExpanded,
                            onDismissRequest = { languageFilterExpanded = false },
                            modifier = Modifier.heightIn(max = 400.dp)
                        ) {
                            DropdownMenuItem(
                                text = { Text("All Languages") },
                                onClick = {
                                    applySearchFilter("lang", null)
                                    languageFilterExpanded = false
                                }
                            )
                            state.filterOptions.languages.forEach { language ->
                                DropdownMenuItem(
                                    text = { Text(language) },
                                    onClick = {
                                        applySearchFilter("lang", language)
                                        languageFilterExpanded = false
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
                        DropdownMenu(
                            expanded = formatFilterExpanded,
                            onDismissRequest = { formatFilterExpanded = false },
                            modifier = Modifier.heightIn(max = 400.dp)
                        ) {
                            DropdownMenuItem(
                                text = { Text("All Formats") },
                                onClick = {
                                    applySearchFilter("format", null)
                                    formatFilterExpanded = false
                                }
                            )
                            state.filterOptions.formats.forEach { format ->
                                DropdownMenuItem(
                                    text = { Text(format.uppercase()) },
                                    onClick = {
                                        applySearchFilter("format", format)
                                        formatFilterExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    OutlinedButton(
                        onClick = {
                            closeDrawer()
                            onOpenLibraries()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.Menu, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Manage Libraries")
                    }

                    NavigationDrawerItem(
                        label = { Text("Settings") },
                        selected = false,
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        onClick = {
                            closeDrawer()
                            onOpenSettings()
                        }
                    )

                    Spacer(Modifier.height(8.dp))

                    if (authState == DropboxAuthState.SignedIn ||
                        currentLibrary?.sourceType != LibrarySourceType.OPDS
                    ) {
                        val signedIn = authState == DropboxAuthState.SignedIn
                        NavigationDrawerItem(
                            label = { Text(if (signedIn) "Logout" else "Sign in to Dropbox") },
                            selected = false,
                            icon = {
                                Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null)
                            },
                            onClick = {
                                if (signedIn) {
                                    appViewModel.logout()
                                    closeDrawer()
                                } else {
                                    signIn()
                                }
                            }
                        )
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        SearchBar(
                            query = state.searchQuery,
                            onQueryChange = viewModel::onSearchQueryChange
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "Menu")
                        }
                    }
                )
            },
            snackbarHost = {
                state.errorMessage?.let { error ->
                    Snackbar(
                        modifier = Modifier.padding(16.dp),
                        action = {
                            TextButton(onClick = viewModel::clearError) {
                                Text("Dismiss")
                            }
                        }
                    ) {
                        Text(error)
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when {
                    currentLibrary == null -> {
                        if (authState == DropboxAuthState.SignedIn) {
                            FileBrowser(
                                onFolderSelected = viewModel::createLibraryFromPath
                            )
                        } else {
                            OnboardingContent(
                                showSignIn = true,
                                onAddLibrary = onOpenLibraries,
                                onSignIn = ::signIn
                            )
                        }
                    }

                    currentLibrary.sourceType == LibrarySourceType.OPDS -> {
                        when {
                            !state.hasData && state.isLoading -> CenteredLoading()
                            !state.hasData && state.errorMessage != null -> MessageWithRetry(
                                message = state.errorMessage.orEmpty(),
                                onRetry = viewModel::refresh
                            )
                            else -> Column(modifier = Modifier.fillMaxSize()) {
                                if (state.isOffline && state.hasData) OfflineBanner()
                                key(currentLibrary.id) {
                                    OpdsBookGridScreen(
                                        libraryId = currentLibrary.id,
                                        books = state.opdsBooks,
                                        isRefreshing = state.isRefreshing,
                                        canLoadMore = state.opdsCanLoadMore,
                                        isLoadingMore = state.opdsLoadingMore,
                                        onLoadMore = viewModel::loadMoreOpds,
                                        onBookSelected = { book ->
                                            onOpenOpdsBook(currentLibrary.id, book.id)
                                        },
                                        onRefresh = viewModel::refresh
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        when {
                            authState == DropboxAuthState.Loading -> CenteredLoading()
                            authState != DropboxAuthState.SignedIn -> {
                                val message = if (authState == DropboxAuthState.Expired) {
                                    "Your Dropbox session expired. Please sign in again."
                                } else {
                                    "Sign in to Dropbox to view this library."
                                }
                                SignInPrompt(message = message, onSignIn = ::signIn)
                            }
                            !state.hasData && state.isLoading -> CenteredLoading()
                            !state.hasData && state.errorMessage != null -> MessageWithRetry(
                                message = state.errorMessage.orEmpty(),
                                onRetry = viewModel::refresh
                            )
                            else -> Column(modifier = Modifier.fillMaxSize()) {
                                if (state.isOffline && state.hasData) OfflineBanner()
                                key(currentLibrary.id) {
                                    BookGridScreen(
                                        books = state.books,
                                        library = currentLibrary,
                                        isRefreshing = state.isRefreshing,
                                        onBookSelected = { book ->
                                            onOpenBook(currentLibrary.id, book.id)
                                        },
                                        onRefresh = viewModel::refresh
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sortLabel(order: SortOrder): String = when (order) {
    SortOrder.TITLE -> "Title"
    SortOrder.AUTHOR -> "Author"
    SortOrder.RECENTLY_ADDED -> "Recently Added"
}

@Composable
private fun CenteredLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun OfflineBanner() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "Offline — showing cached books",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun OnboardingContent(
    showSignIn: Boolean,
    onAddLibrary: () -> Unit,
    onSignIn: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
    ) {
        Icon(
            Icons.AutoMirrored.Filled.LibraryBooks,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Add a Dropbox or OPDS library to get started, or sign in to Dropbox to browse folders.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAddLibrary) {
            Text("Add Library")
        }
        if (showSignIn) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onSignIn) {
                Text("Sign in to Dropbox")
            }
        }
    }
}

@Composable
private fun SignInPrompt(
    message: String,
    onSignIn: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onSignIn) {
            Text("Sign in to Dropbox")
        }
    }
}

@Composable
private fun MessageWithRetry(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) {
            Text("Retry")
        }
    }
}
