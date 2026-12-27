package com.example.calibreboxnew

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.dropbox.core.android.Auth
import com.dropbox.core.android.AuthActivity
import com.example.calibreboxnew.model.ThemeMode
import com.example.calibreboxnew.ui.SettingsScreen
import com.example.calibreboxnew.ui.book.DropboxBookDetailsScreen
import com.example.calibreboxnew.ui.book.OpdsBookDetailsScreen
import com.example.calibreboxnew.ui.library.LibrariesScreen
import com.example.calibreboxnew.ui.library.LibraryScreen
import com.example.calibreboxnew.ui.navigation.BookRoute
import com.example.calibreboxnew.ui.navigation.LibrariesRoute
import com.example.calibreboxnew.ui.navigation.LibraryRoute
import com.example.calibreboxnew.ui.navigation.OpdsBookRoute
import com.example.calibreboxnew.ui.navigation.SettingsRoute
import com.example.calibreboxnew.ui.theme.CalibreBoxNewTheme
import com.example.calibreboxnew.ui.viewmodel.AppViewModel
import com.example.calibreboxnew.ui.viewmodel.BookDetailsViewModel
import com.example.calibreboxnew.ui.viewmodel.LibrariesViewModel
import com.example.calibreboxnew.ui.viewmodel.LibraryViewModel
import com.example.calibreboxnew.ui.viewmodel.OpdsBookDetailsViewModel
import com.example.calibreboxnew.ui.viewmodel.SettingsViewModel
import com.example.calibreboxnew.ui.viewmodel.ViewModelFactories

class MainActivity : ComponentActivity() {

    private val appViewModel: AppViewModel by viewModels {
        ViewModelFactories.app(application as CalibreBoxApp)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val themeMode by appViewModel.themeMode.collectAsStateWithLifecycle()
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
                val app = application as CalibreBoxApp
                val navController = rememberNavController()
                NavHost(
                    navController = navController,
                    startDestination = LibraryRoute
                ) {
                    composable<LibraryRoute> {
                        val libraryViewModel: LibraryViewModel = viewModel(
                            factory = ViewModelFactories.library(app)
                        )
                        LibraryScreen(
                            appViewModel = appViewModel,
                            viewModel = libraryViewModel,
                            onOpenSettings = {
                                navController.navigate(SettingsRoute) { launchSingleTop = true }
                            },
                            onOpenLibraries = {
                                navController.navigate(LibrariesRoute) { launchSingleTop = true }
                            },
                            onOpenBook = { libraryId, bookId ->
                                navController.navigate(BookRoute(libraryId, bookId)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenOpdsBook = { libraryId, bookId ->
                                navController.navigate(OpdsBookRoute(libraryId, bookId)) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }

                    composable<BookRoute> { entry ->
                        val route = entry.toRoute<BookRoute>()
                        val detailsViewModel: BookDetailsViewModel = viewModel(
                            key = "book-${route.libraryId}-${route.bookId}",
                            factory = ViewModelFactories.bookDetails(
                                app = app,
                                libraryId = route.libraryId,
                                bookId = route.bookId
                            )
                        )
                        DropboxBookDetailsScreen(
                            viewModel = detailsViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<OpdsBookRoute> { entry ->
                        val route = entry.toRoute<OpdsBookRoute>()
                        val detailsViewModel: OpdsBookDetailsViewModel = viewModel(
                            key = "opds-${route.libraryId}-${route.bookId}",
                            factory = ViewModelFactories.opdsBookDetails(
                                app = app,
                                libraryId = route.libraryId,
                                bookId = route.bookId
                            )
                        )
                        OpdsBookDetailsScreen(
                            viewModel = detailsViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<SettingsRoute> {
                        val settingsViewModel: SettingsViewModel = viewModel(
                            factory = ViewModelFactories.settings(app)
                        )
                        val uiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
                        SettingsRouteContent(
                            viewModel = settingsViewModel,
                            uiState = uiState,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<LibrariesRoute> {
                        val librariesViewModel: LibrariesViewModel = viewModel(
                            factory = ViewModelFactories.libraries(app)
                        )
                        LibrariesScreen(
                            viewModel = librariesViewModel,
                            onBack = { navController.popBackStack() },
                            onDropboxLogin = { appViewModel.startDropboxLogin() }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val credential = Auth.getDbxCredential() ?: return
        // The Dropbox SDK keeps the result in an in-memory static field. Consume it once so
        // activity recreation or logout cannot replay a stale credential.
        AuthActivity.result = null
        appViewModel.onOAuthCredential(credential)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.compose.runtime.Composable
private fun SettingsRouteContent(
    viewModel: SettingsViewModel,
    uiState: com.example.calibreboxnew.ui.viewmodel.SettingsUiState,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        SettingsScreen(
            uiState = uiState,
            onThemeModeChange = viewModel::setThemeMode,
            onDownloadFolderChange = viewModel::setDownloadFolder,
            onErrorShown = viewModel::clearError,
            modifier = Modifier.padding(padding)
        )
    }
}
