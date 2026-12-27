package com.example.calibreboxnew.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.calibreboxnew.AppContainer
import com.example.calibreboxnew.model.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val downloadFolderUri: String? = null,
    val folderDisplayName: String = "Downloads (default)",
    val errorMessage: String? = null
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val settings = container.settingsRepository
    private val context = container.appContext
    private val errorMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SettingsUiState> = combine(
        settings.themeMode,
        settings.downloadFolderUri,
        errorMessage
    ) { theme, folderUri, error ->
        SettingsUiState(
            themeMode = theme,
            downloadFolderUri = folderUri,
            folderDisplayName = folderUri?.let { folderDisplayName(context, Uri.parse(it)) }
                ?: "Downloads (default)",
            errorMessage = error
        )
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, SettingsUiState())

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settings.setThemeMode(mode)
        }
    }

    fun setDownloadFolder(uri: Uri?) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val oldUri = settings.getDownloadFolderUri()?.let(Uri::parse)
                    if (oldUri != null && oldUri != uri) {
                        releasePersistedPermission(context, oldUri)
                    }
                    if (uri != null) {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        context.contentResolver.takePersistableUriPermission(uri, flags)
                    }
                    settings.setDownloadFolderUri(uri?.toString())
                    null
                } catch (e: SecurityException) {
                    "Could not access the selected folder: ${e.localizedMessage}"
                }
            }
            errorMessage.value = result
        }
    }

    fun clearError() {
        errorMessage.value = null
    }

    private fun releasePersistedPermission(context: Context, uri: Uri) {
        context.contentResolver.persistedUriPermissions
            .filter { it.uri == uri }
            .forEach { permission ->
                var flags = 0
                if (permission.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (permission.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                if (flags != 0) {
                    runCatching { context.contentResolver.releasePersistableUriPermission(uri, flags) }
                }
            }
    }

    private fun folderDisplayName(context: Context, treeUri: Uri): String {
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return "Selected folder"
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val cursor = context.contentResolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )
        cursor?.use {
            if (it.moveToFirst()) {
                val name = it.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return "Selected folder"
    }
}
