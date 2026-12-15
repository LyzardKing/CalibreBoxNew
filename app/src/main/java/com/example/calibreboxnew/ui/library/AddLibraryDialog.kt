package com.example.calibreboxnew.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.calibreboxnew.db.DatabaseHelper
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.utils.DropboxUrlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.UUID

@Composable
fun AddLibraryDialog(
    isDropboxLoggedIn: Boolean,
    onDropboxLogin: () -> Unit,
    onDismiss: () -> Unit,
    onLibraryAdded: (Library) -> Unit
) {
    var sourceType by remember { mutableStateOf(LibrarySourceType.DROPBOX) }
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    var libraryInput by remember { mutableStateOf("") }
    var libraryName by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isValidating by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Library") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box {
                    OutlinedButton(
                        onClick = { sourceMenuExpanded = true },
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
                                errorMessage = null
                                sourceMenuExpanded = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("OPDS") },
                            onClick = {
                                sourceType = LibrarySourceType.OPDS
                                libraryInput = ""
                                libraryName = ""
                                errorMessage = null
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
                        errorMessage = null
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
                    onValueChange = { libraryName = it },
                    label = { Text("Library Name") },
                    placeholder = { Text("My Books") },
                    modifier = Modifier.fillMaxWidth()
                )

                if (errorMessage != null) {
                    Text(
                        text = errorMessage!!,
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
            val context = LocalContext.current
            val scope = rememberCoroutineScope()

            TextButton(
                onClick = {
                    val trimmedInput = libraryInput.trim()
                    val trimmedName = libraryName.trim()

                    if (trimmedInput.isEmpty()) {
                        errorMessage = "Please enter a path or URL"
                        return@TextButton
                    }

                    if (trimmedName.isEmpty()) {
                        errorMessage = "Please enter a library name"
                        return@TextButton
                    }

                    if (sourceType == LibrarySourceType.OPDS) {
                        val uri = runCatching { URI(trimmedInput) }.getOrNull()
                        if (uri == null ||
                            uri.scheme !in setOf("http", "https") ||
                            uri.host.isNullOrBlank()
                        ) {
                            errorMessage =
                                "Please enter a valid OPDS URL starting with http:// or https://"
                            return@TextButton
                        }

                        onLibraryAdded(
                            Library(
                                id = UUID.randomUUID().toString(),
                                name = trimmedName,
                                dropboxPath = "",
                                sourceType = LibrarySourceType.OPDS,
                                opdsUrl = uri.toASCIIString()
                            )
                        )
                        return@TextButton
                    }

                    var extractedPath = DropboxUrlParser.extractPath(trimmedInput)
                    val resolvedName = trimmedName
                    var sharedLink: String? = null

                    if (extractedPath == null) {
                        errorMessage = "Invalid path format"
                        return@TextButton
                    }

                    if (DropboxUrlParser.isSharedLink(extractedPath)) {
                        sharedLink = extractedPath
                        extractedPath = "/" + resolvedName.replace(" ", "_")
                    }

                    val finalPath = extractedPath
                    val finalSharedLink = sharedLink

                    isValidating = true
                    errorMessage = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                DatabaseHelper.init(
                                    context,
                                    finalPath,
                                    sharedLinkUrl = finalSharedLink,
                                    libraryId = "temp_validation"
                                )
                            }

                            onLibraryAdded(
                                Library(
                                    id = UUID.randomUUID().toString(),
                                    name = resolvedName,
                                    dropboxPath = finalPath,
                                    isDefault = false,
                                    sharedLinkUrl = finalSharedLink
                                )
                            )
                        } catch (e: Exception) {
                            isValidating = false
                            errorMessage = when {
                                e.message?.contains("not_found") == true ->
                                    "Library not found. Please check the path."
                                e.message?.contains("insufficient_permissions") == true ||
                                    e.message?.contains("access_error") == true ->
                                    "Permission denied. Make sure the library is shared with you."
                                else ->
                                    "Failed to access library: ${e.message}"
                            }
                        }
                    }
                },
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
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
