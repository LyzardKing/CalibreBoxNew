package com.example.calibreboxnew.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.calibreboxnew.CalibreBoxApp
import com.example.calibreboxnew.data.auth.DropboxAuthState
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.ThemeMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(private val app: CalibreBoxApp) : ViewModel() {

    private val container get() = app.container
    private val settings get() = container.settingsRepository

    val themeMode: StateFlow<ThemeMode> = settings.themeMode.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        ThemeMode.SYSTEM
    )

    val authState: StateFlow<DropboxAuthState> = container.dropboxSession.authState

    val libraries: StateFlow<List<Library>> = settings.libraries.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        emptyList()
    )

    val isOnline: StateFlow<Boolean> = container.networkMonitor.isOnline
        .map { it }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            container.networkMonitor.isCurrentlyOnline()
        )

    fun selectLibrary(libraryId: String) {
        viewModelScope.launch {
            settings.setCurrentLibraryId(libraryId)
        }
    }

    fun startDropboxLogin() {
        container.dropboxSession.startLogin(app)
    }

    fun logout() {
        viewModelScope.launch {
            container.logoutDropbox()
        }
    }

    fun onOAuthCredential(credential: com.dropbox.core.oauth.DbxCredential) {
        // Save on the application scope so a configuration change right after login cannot
        // cancel the credential write.
        container.applicationScope.launch {
            container.dropboxSession.onOAuthCredential(credential)
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settings.setThemeMode(mode)
        }
    }
}
