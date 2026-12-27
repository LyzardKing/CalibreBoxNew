package com.example.calibreboxnew.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.calibreboxnew.AppContainer
import com.example.calibreboxnew.data.auth.DropboxAuthState
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.utils.DropboxUrlParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID

data class AddLibraryState(
    val isAdding: Boolean = false,
    val errorMessage: String? = null,
    val succeeded: Boolean = false
)

data class LibrariesUiState(
    val libraries: List<Library> = emptyList(),
    val authState: DropboxAuthState = DropboxAuthState.Loading,
    val addState: AddLibraryState = AddLibraryState()
)

class LibrariesViewModel(private val container: AppContainer) : ViewModel() {

    private val settings = container.settingsRepository
    private val addState = MutableStateFlow(AddLibraryState())

    val uiState: StateFlow<LibrariesUiState> = combine(
        settings.libraries,
        container.dropboxSession.authState,
        addState
    ) { libraries, auth, add ->
        LibrariesUiState(libraries = libraries, authState = auth, addState = add)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibrariesUiState())

    fun resetAddState() {
        addState.value = AddLibraryState()
    }

    fun addLibrary(input: String, name: String, sourceType: LibrarySourceType) {
        val trimmedInput = input.trim()
        val trimmedName = name.trim()
        if (trimmedInput.isEmpty()) {
            addState.value = AddLibraryState(errorMessage = "Please enter a path or URL")
            return
        }
        if (trimmedName.isEmpty()) {
            addState.value = AddLibraryState(errorMessage = "Please enter a library name")
            return
        }
        if (sourceType == LibrarySourceType.OPDS) {
            val uri = runCatching { URI(trimmedInput) }.getOrNull()
            if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
                addState.value = AddLibraryState(
                    errorMessage = "Please enter a valid OPDS URL starting with http:// or https://"
                )
                return
            }
            addState.value = AddLibraryState(isAdding = true)
            viewModelScope.launch {
                val library = Library(
                    id = UUID.randomUUID().toString(),
                    name = trimmedName,
                    dropboxPath = "",
                    sourceType = LibrarySourceType.OPDS,
                    opdsUrl = uri.toASCIIString()
                )
                val added = settings.addLibrary(library)
                if (added) {
                    settings.setCurrentLibraryId(library.id)
                    addState.value = AddLibraryState(succeeded = true)
                } else {
                    addState.value = AddLibraryState(errorMessage = "This library is already configured.")
                }
            }
            return
        }

        val extracted = DropboxUrlParser.extractPath(trimmedInput)
        if (extracted == null) {
            addState.value = AddLibraryState(errorMessage = "Invalid Dropbox path or URL")
            return
        }
        val sharedLink = if (DropboxUrlParser.isSharedLink(extracted)) extracted else null
        val path = if (sharedLink != null) {
            "/" + trimmedName.replace(" ", "_")
        } else {
            extracted
        }
        addState.value = AddLibraryState(isAdding = true)
        viewModelScope.launch {
            val validation = container.validateDropboxLibrary(path, sharedLink)
            if (validation.isFailure) {
                addState.value = AddLibraryState(
                    errorMessage = validation.exceptionOrNull()?.message ?: "Failed to access library."
                )
                return@launch
            }
            val library = Library(
                id = UUID.randomUUID().toString(),
                name = trimmedName,
                dropboxPath = path,
                isDefault = false,
                sharedLinkUrl = sharedLink
            )
            val added = settings.addLibrary(library)
            if (added) {
                settings.setCurrentLibraryId(library.id)
                addState.value = AddLibraryState(succeeded = true)
            } else {
                addState.value = AddLibraryState(errorMessage = "This library is already configured.")
            }
        }
    }

    fun updateLibrary(library: Library) {
        viewModelScope.launch {
            settings.updateLibrary(library)
        }
    }

    fun setDefaultLibrary(library: Library) {
        viewModelScope.launch {
            settings.updateLibrary(library.copy(isDefault = true))
        }
    }

    fun removeLibrary(library: Library) {
        viewModelScope.launch {
            settings.removeLibrary(library.id)
            settings.removeLibraryMetadata(library.id)
            container.deleteLibraryData(library.id)
        }
    }
}
