package com.example.calibreboxnew.ui.book

import android.Manifest
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.calibreboxnew.opds.OpdsBook
import com.example.calibreboxnew.opds.OpdsLink
import java.util.Locale
import androidx.core.net.toUri

@Composable
fun OpdsBookDetailsPage(
    book: OpdsBook,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var pendingDownload by remember { mutableStateOf<OpdsLink?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val link = pendingDownload
        pendingDownload = null
        if (granted && link != null) {
            queueOpdsDownload(context, book.title, link)
        } else if (!granted) {
            Toast.makeText(
                context,
                "Storage permission is required to download this book",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
    ) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                if (book.authors.isNotEmpty()) {
                    Text(
                        text = book.authors.joinToString(", "),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                book.description?.takeIf(String::isNotBlank)?.let { description ->
                    HorizontalDivider(Modifier.padding(vertical = 16.dp))
                    Text(
                        text = description.replace(Regex("<[^>]*>"), " ").trim(),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                Text(
                    "Available formats",
                    style = MaterialTheme.typography.titleMedium
                )
                if (book.acquisitions.isEmpty()) {
                    Text(
                        "No downloadable formats were provided by this catalog.",
                        modifier = Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    book.acquisitions.forEach { link ->
                        val label = link.title ?: link.type ?: "Download"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(label, modifier = Modifier.weight(1f))
                            Button(
                                onClick = {
                                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.WRITE_EXTERNAL_STORAGE
                                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                    ) {
                                        pendingDownload = link
                                        permissionLauncher.launch(
                                            Manifest.permission.WRITE_EXTERNAL_STORAGE
                                        )
                                    } else {
                                        queueOpdsDownload(context, book.title, link)
                                    }
                                }
                            ) {
                                Text("Download")
                            }
                        }
                    }
                }

    }
}

private fun queueOpdsDownload(context: Context, title: String, link: OpdsLink) {
    val uri = runCatching { link.href.toUri() }.getOrNull()
    if (uri == null || uri.scheme !in setOf("http", "https")) {
        Toast.makeText(context, "The catalog provided an invalid download link", Toast.LENGTH_LONG).show()
        return
    }

    val extension = extensionFor(link)
    val safeTitle = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "book" }
    val fileName = "$safeTitle.$extension"
    try {
        val request = DownloadManager.Request(uri)
            .setTitle(fileName)
            .setDescription("Downloading from OPDS")
            .setMimeType(link.type ?: "application/octet-stream")
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        val downloadManager = context.getSystemService(DownloadManager::class.java)
            ?: throw IllegalStateException("Download service is unavailable")
        downloadManager.enqueue(request)
        Toast.makeText(context, "Download started: $fileName", Toast.LENGTH_SHORT).show()
    } catch (e: IllegalArgumentException) {
        Toast.makeText(context, "Could not start download: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
    } catch (e: SecurityException) {
        Toast.makeText(context, "Download permission was denied", Toast.LENGTH_LONG).show()
    }
}

private fun extensionFor(link: OpdsLink): String {
    val mimeType = link.type?.substringBefore(';')?.lowercase(Locale.ROOT)
    return when (mimeType) {
        "application/epub+zip" -> "epub"
        "application/x-mobipocket-ebook" -> "mobi"
        "application/pdf" -> "pdf"
        "application/zip" -> "zip"
        "text/html" -> "html"
        else -> link.href.toUri().lastPathSegment
            ?.substringAfterLast('.', "")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
            ?.lowercase(Locale.ROOT)
            ?: "bin"
    }
}
