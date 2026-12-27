package com.example.calibreboxnew.dropbox

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import com.example.calibreboxnew.CalibreBoxApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * ContentProvider that downloads files from Dropbox on demand. This allows showing the
 * Intent chooser immediately while deferring the actual download until the user selects an app.
 */
class DropboxFileProvider : ContentProvider() {

    companion object {
        private const val TAG = "DropboxFileProvider"
        private const val AUTHORITY_SUFFIX = ".dropboxprovider"

        fun createUri(
            authority: String,
            dropboxPath: String,
            fileName: String,
            format: String,
            mimeType: String,
            sharedLinkUrl: String? = null
        ): Uri {
            val extension = safeExtension(format)
            return "content://$authority$AUTHORITY_SUFFIX".toUri()
                .buildUpon()
                .appendPath("file.$extension")
                .appendQueryParameter("path", dropboxPath)
                .appendQueryParameter("fileName", fileName)
                .appendQueryParameter("format", format)
                .appendQueryParameter("mimeType", mimeType)
                .apply {
                    if (sharedLinkUrl != null) {
                        appendQueryParameter("sharedLinkUrl", sharedLinkUrl)
                    }
                }
                .build()
        }

        private fun safeExtension(format: String): String =
            format.lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "bin"

        private fun cacheFile(
            context: android.content.Context,
            dropboxPath: String,
            fileName: String,
            format: String,
            sharedLinkUrl: String?
        ): File {
            val booksDir = File(context.cacheDir, "books").apply { mkdirs() }
            val identity = "$dropboxPath|$fileName|$format|${sharedLinkUrl.orEmpty()}"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(identity.toByteArray(Charsets.UTF_8))
                .take(12)
                .joinToString("") { "%02x".format(it) }
            return File(booksDir, "temp_$digest.${safeExtension(format)}")
        }
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val context = context ?: throw FileNotFoundException("Context is unavailable")
        val dropboxPath = uri.getQueryParameter("path")
            ?: throw FileNotFoundException("Missing path parameter")
        val fileName = uri.getQueryParameter("fileName")
            ?: throw FileNotFoundException("Missing fileName parameter")
        val format = uri.getQueryParameter("format")
            ?: throw FileNotFoundException("Missing format parameter")
        val sharedLinkUrl = uri.getQueryParameter("sharedLinkUrl")

        try {
            val tempFile = cacheFile(context, dropboxPath, fileName, format, sharedLinkUrl)
            if (!tempFile.exists() || tempFile.length() == 0L) {
                val app = context.applicationContext as CalibreBoxApp
                tempFile.outputStream().use { stream ->
                    runBlocking(Dispatchers.IO) {
                        if (sharedLinkUrl != null) {
                            app.container.dropboxApi.downloadSharedFile(sharedLinkUrl, dropboxPath, stream)
                        } else {
                            app.container.dropboxApi.downloadFile(dropboxPath, stream)
                        }
                    }
                }
                tempFile.setLastModified(System.currentTimeMillis())
            }
            if (!tempFile.exists() || tempFile.length() == 0L) {
                throw FileNotFoundException("Download failed or file is empty")
            }
            return ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error opening Dropbox file", e)
            throw FileNotFoundException(e.message ?: "Failed to download file")
        }
    }

    override fun getType(uri: Uri): String {
        uri.getQueryParameter("mimeType")?.takeIf(String::isNotBlank)?.let { return it }
        val format = uri.getQueryParameter("format")
        if (format != null) {
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(format.lowercase())
                ?: "application/octet-stream"
        }
        return "application/octet-stream"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val fileName = uri.getQueryParameter("fileName") ?: return null
        val format = uri.getQueryParameter("format") ?: return null
        val dropboxPath = uri.getQueryParameter("path").orEmpty()
        val sharedLinkUrl = uri.getQueryParameter("sharedLinkUrl")
        val displayName = "$fileName.${format.lowercase()}"

        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        val values = arrayOfNulls<Any>(columns.size)
        for (i in columns.indices) {
            when (columns[i]) {
                OpenableColumns.DISPLAY_NAME -> values[i] = displayName
                OpenableColumns.SIZE -> {
                    val ctx = context
                    values[i] = if (ctx != null) {
                        val file = cacheFile(ctx, dropboxPath, fileName, format, sharedLinkUrl)
                        if (file.exists()) file.length() else null
                    } else {
                        null
                    }
                }
            }
        }
        cursor.addRow(values)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("Insert not supported")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("Delete not supported")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        throw UnsupportedOperationException("Update not supported")
    }
}
