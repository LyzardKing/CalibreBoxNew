package com.example.calibreboxnew.data.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.calibreboxnew.CalibreBoxApp
import com.example.calibreboxnew.data.auth.DropboxApi
import com.example.calibreboxnew.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

class DownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val request = DownloadRequest.fromInputData(inputData)
            ?: return Result.failure(workDataOf(DownloadRequest.KEY_ERROR to "Invalid download request."))
        val container = (applicationContext as CalibreBoxApp).container
        return try {
            val saved = container.downloadPerformer.perform(request)
            Result.success(workDataOf(DownloadRequest.KEY_URI to saved.uri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (runAttemptCount < MAX_RETRIES) {
                Result.retry()
            } else {
                Result.failure(workDataOf(DownloadRequest.KEY_ERROR to (e.message ?: "Download failed.")))
            }
        } catch (e: Exception) {
            Result.failure(workDataOf(DownloadRequest.KEY_ERROR to (e.message ?: "Download failed.")))
        }
    }

    private companion object {
        const val MAX_RETRIES = 3
    }
}

/** Downloads a requested file into the user's chosen folder or Downloads and records it. */
class DownloadPerformer(
    private val context: Context,
    private val dropboxApi: DropboxApi,
    private val settingsRepository: SettingsRepository,
    private val store: DownloadStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun perform(request: DownloadRequest): DownloadedFile = withContext(ioDispatcher) {
        val displayName = sanitizeFileName(request.displayName)
        val resolver = context.contentResolver
        val treeUri = settingsRepository.getDownloadFolderUri()?.let(Uri::parse)
        val saved = when {
            treeUri != null -> saveToTree(treeUri, displayName, request)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                saveToMediaStore(displayName, request)
            else -> saveToLegacyDownloads(displayName, request)
        }
        val entry = DownloadedFile(
            libraryId = request.libraryId,
            bookKey = request.bookKey,
            format = request.format,
            displayName = displayName,
            uri = saved.toString(),
            savedAt = System.currentTimeMillis()
        )
        store.save(entry)
        entry
    }

    private suspend fun saveToTree(treeUri: Uri, displayName: String, request: DownloadRequest): Uri {
        val resolver = context.contentResolver
        val documentId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val fileUri = DocumentsContract.createDocument(resolver, parentUri, request.mimeType, displayName)
            ?: throw IOException("Could not create file in the selected download folder.")
        try {
            resolver.openOutputStream(fileUri)?.use { output -> writeContent(request, output) }
                ?: throw IOException("Could not open file in the selected download folder.")
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, fileUri) }
            throw e
        }
        return fileUri
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private suspend fun saveToMediaStore(displayName: String, request: DownloadRequest): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, request.mimeType)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IOException("Failed to create download entry.")
        try {
            resolver.openOutputStream(uri)?.use { output -> writeContent(request, output) }
                ?: throw IOException("Could not open output stream for Downloads.")
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri
    }

    private suspend fun saveToLegacyDownloads(displayName: String, request: DownloadRequest): Uri {
        @Suppress("DEPRECATION")
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
            throw IOException("Could not create Downloads directory.")
        }
        val file = File(downloadsDir, displayName)
        try {
            file.outputStream().use { output -> writeContent(request, output) }
        } catch (e: Exception) {
            runCatching { file.delete() }
            throw e
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private suspend fun writeContent(request: DownloadRequest, output: OutputStream) {
        when (val source = request.source) {
            is DownloadSource.Dropbox -> {
                if (source.sharedLinkUrl != null) {
                    dropboxApi.downloadSharedFile(source.sharedLinkUrl, source.path, output)
                } else {
                    dropboxApi.downloadFile(source.path, output)
                }
            }
            is DownloadSource.Opds -> downloadHttp(source.url, output)
        }
        output.flush()
    }

    private fun downloadHttp(url: String, output: OutputStream) {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            throw IOException("The catalog provided an invalid download link.")
        }
        val connection = URL(uri.toASCIIString()).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "CalibreBoxNew/1.0")
            connection.setRequestProperty("Accept", "*/*")
            val status = connection.responseCode
            if (status !in 200..299) {
                throw IOException("Server returned HTTP $status.")
            }
            connection.inputStream.use { input -> input.copyTo(output) }
        } finally {
            connection.disconnect()
        }
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(180).ifBlank { "book" }
}
