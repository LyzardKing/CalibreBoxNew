package com.example.calibreboxnew.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.ui.viewmodel.AddLibraryState
import com.example.calibreboxnew.utils.DropboxUrlParser
import java.net.URI

@Composable
fun AddLibraryDialog(
    isDropboxLoggedIn: Boolean,
    addState: AddLibraryState,
    onAddLibrary: (input: String, name: String, sourceType: LibrarySourceType) -> Unit,
    onResetAddState: () -> Unit,
    onDropboxLogin: () -> Unit,
    onDismiss: () -> Unit,
    onLibraryAdded: () -> Unit
) {
    var sourceType by remember { mutableStateOf(LibrarySourceType.DROPBOX) }
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    var libraryInput by remember { mutableStateOf("") }
    var libraryName by remember { mutableStateOf("") }
    val errorMessage = addState.errorMessage
    val isValidating = addState.isAdding

    LaunchedEffect(addState.succeeded) {
        if (addState.succeeded) onLibraryAdded()
    }

    fun clearError() {
        if (addState.errorMessage != null || addState.succeeded) onResetAddState()
    }

    AlertDialog(
        onDismissRequest = { if (!isValidating) onDismiss() },
        title = { Text("Add Library") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box {
                    OutlinedButton(
                        onClick = { sourceMenuExpanded = true },
                        enabled = !isValidating,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Source: ${
                                if (sourceType == LibrarySourceType.DROPBOX) "Dropbox" else "OPDS"
                            }"
                        )
                    }
                    DropdownMenu(
                        expanded = sourceMenuExpanded,
                        onDismissRequest = { sourceMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Dropbox") },
                            onClick = {
                                sourceType = LibrarySourceType.DROPBOX
                                libraryInput = ""
                                libraryName = ""
                                clearError()
                                sourceMenuExpanded = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("OPDS") },
                            onClick = {
                                sourceType = LibrarySourceType.OPDS
                                libraryInput = ""
                                libraryName = ""
                                clearError()
                                sourceMenuExpanded = false
                            }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (sourceType == LibrarySourceType.DROPBOX) {
                    if (!isDropboxLoggedIn) {
                        OutlinedButton(
                            onClick = onDropboxLogin,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            Text("Sign in to Dropbox")
                        }
                    }

                    Text(
                        "Enter a Dropbox shared URL or folder path:",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    Text(
                        "Shared links allow anonymous access without adding the folder to your Dropbox account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                } else {
                    Text(
                        "Enter the URL of an OPDS catalog. HTTP connections are unencrypted; use HTTPS where possible.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                OutlinedTextField(
                    value = libraryInput,
                    onValueChange = {
                        libraryInput = it
                        clearError()
                        if (libraryName.isEmpty()) {
                            when (sourceType) {
                                LibrarySourceType.DROPBOX -> {
                                    val extracted = DropboxUrlParser.extractPath(it)
                                    if (extracted != null) {
                                        libraryName = Library.getDisplayNameFromPath(extracted)
                                    }
                                }
                                LibrarySourceType.OPDS -> {
                                    libraryName = runCatching {
                                        URI(it.trim()).host
                                            ?.substringBefore('.')
                                            ?.replaceFirstChar { character -> character.uppercase() }
                                    }.getOrNull().orEmpty()
                                }
                            }
                        }
                    },
                    enabled = !isValidating,
                    label = {
                        Text(
                            if (sourceType == LibrarySourceType.DROPBOX) {
                                "Shared URL or Path"
                            } else {
                                "OPDS Catalog URL"
                            }
                        )
                    },
                    placeholder = {
                        Text(
                            if (sourceType == LibrarySourceType.DROPBOX) {
                                "e.g., /Calibre Library"
                            } else {
                                "https://example.com/opds"
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    isError = errorMessage != null,
                    singleLine = sourceType == LibrarySourceType.OPDS,
                    maxLines = if (sourceType == LibrarySourceType.DROPBOX) 3 else 1
                )

                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = libraryName,
                    onValueChange = {
                        libraryName = it
                        clearError()
                    },
                    enabled = !isValidating,
                    label = { Text("Library Name") },
                    placeholder = { Text("My Books") },
                    modifier = Modifier.fillMaxWidth()
                )

                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                if (sourceType == LibrarySourceType.DROPBOX) {
                    Text(
                        "Examples:\n• /My Books\n• https://www.dropbox.com/home/Library\n• https://www.dropbox.com/scl/fo/... (shared link)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAddLibrary(libraryInput, libraryName, sourceType) },
                enabled = !isValidating
            ) {
                if (isValidating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (isValidating) "Validating..." else "Add")
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!isValidating) onDismiss() }) {
                Text("Cancel")
            }
        }
    )
}
