package com.example.calibreboxnew.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.calibreboxnew.data.auth.DropboxAuthState
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.ui.viewmodel.LibrariesViewModel
import com.example.calibreboxnew.utils.DropboxUrlParser

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibrariesScreen(
    viewModel: LibrariesViewModel,
    onBack: () -> Unit,
    onDropboxLogin: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var editingLibrary by remember { mutableStateOf<Library?>(null) }
    var deletingLibrary by remember { mutableStateOf<Library?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Manage Libraries") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Library")
                    }
                }
            )
        }
    ) { padding ->
        if (uiState.libraries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.Book,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "No libraries configured",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(uiState.libraries, key = { it.id }) { library ->
                    LibraryItem(
                        library = library,
                        onEdit = { editingLibrary = library },
                        onDelete = { deletingLibrary = library }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddLibraryDialog(
            isDropboxLoggedIn = uiState.authState == DropboxAuthState.SignedIn,
            addState = uiState.addState,
            onAddLibrary = { input, name, sourceType ->
                viewModel.addLibrary(input, name, sourceType)
            },
            onResetAddState = viewModel::resetAddState,
            onDropboxLogin = onDropboxLogin,
            onDismiss = {
                showAddDialog = false
                viewModel.resetAddState()
            },
            onLibraryAdded = {
                showAddDialog = false
                viewModel.resetAddState()
            }
        )
    }

    editingLibrary?.let { library ->
        EditLibraryDialog(
            library = library,
            onDismiss = { editingLibrary = null },
            onLibraryUpdated = { updated ->
                viewModel.updateLibrary(updated)
                editingLibrary = null
            }
        )
    }

    deletingLibrary?.let { library ->
        AlertDialog(
            onDismissRequest = { deletingLibrary = null },
            title = { Text("Delete Library?") },
            text = { Text("Are you sure you want to remove \"${library.name}\"? This won't delete any files in your cloud storage, but cached data and downloaded copies on this device will be cleared.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.removeLibrary(library)
                        deletingLibrary = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingLibrary = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun LibraryItem(
    library: Library,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        library.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (library.isDefault) {
                        Spacer(Modifier.width(8.dp))
                        AssistChip(
                            onClick = {},
                            label = { Text("Default", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(24.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (library.sourceType == LibrarySourceType.OPDS) {
                        "OPDS · ${library.opdsUrl.orEmpty()}"
                    } else {
                        "Dropbox · ${library.dropboxPath}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit")
                }
                IconButton(
                    onClick = onDelete,
                    enabled = !library.isDefault
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = if (library.isDefault) MaterialTheme.colorScheme.outline
                        else MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
fun EditLibraryDialog(
    library: Library,
    onDismiss: () -> Unit,
    onLibraryUpdated: (Library) -> Unit
) {
    var libraryName by remember { mutableStateOf(library.name) }
    var libraryLocation by remember {
        mutableStateOf(library.opdsUrl ?: library.dropboxPath)
    }
    var isDefault by remember { mutableStateOf(library.isDefault) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Library") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = libraryName,
                    onValueChange = {
                        libraryName = it
                        errorMessage = null
                    },
                    label = { Text("Library Name") },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = libraryLocation,
                    onValueChange = {
                        libraryLocation = it
                        errorMessage = null
                    },
                    label = {
                        Text(
                            if (library.sourceType == LibrarySourceType.OPDS) {
                                "OPDS Catalog URL"
                            } else {
                                "Dropbox Path"
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isDefault,
                        onCheckedChange = { isDefault = it }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Set as default library")
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedName = libraryName.trim()
                    val trimmedLocation = libraryLocation.trim()

                    if (trimmedName.isEmpty()) {
                        errorMessage = "Please enter a library name"
                        return@TextButton
                    }

                    val updatedLibrary = when (library.sourceType) {
                        LibrarySourceType.DROPBOX -> {
                            if (trimmedLocation.isEmpty() ||
                                !DropboxUrlParser.isValidPath(trimmedLocation)
                            ) {
                                errorMessage = "Please enter a valid path starting with /"
                                return@TextButton
                            }
                            library.copy(
                                name = trimmedName,
                                dropboxPath = trimmedLocation,
                                isDefault = isDefault
                            )
                        }
                        LibrarySourceType.OPDS -> {
                            val uri = runCatching { java.net.URI(trimmedLocation) }.getOrNull()
                            if (uri == null ||
                                uri.scheme !in setOf("http", "https") ||
                                uri.host.isNullOrBlank()
                            ) {
                                errorMessage =
                                    "Please enter a valid OPDS URL starting with http:// or https://"
                                return@TextButton
                            }
                            library.copy(
                                name = trimmedName,
                                opdsUrl = uri.toASCIIString(),
                                isDefault = isDefault
                            )
                        }
                    }

                    onLibraryUpdated(updatedLibrary)
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
