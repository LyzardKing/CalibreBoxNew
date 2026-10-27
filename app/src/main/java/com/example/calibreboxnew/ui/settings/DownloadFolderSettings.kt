package com.example.calibreboxnew.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

object DownloadFolderSettings {
    private const val PREFERENCES_NAME = "app_settings"
    private const val DOWNLOAD_FOLDER_KEY = "download_folder_uri"

    fun getTreeUri(context: Context): Uri? {
        val value = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(DOWNLOAD_FOLDER_KEY, null)
        return value?.let(Uri::parse)
    }

    fun setTreeUri(context: Context, uri: Uri?) {
        val oldUri = getTreeUri(context)
        if (oldUri != null && oldUri != uri) {
            context.contentResolver.persistedUriPermissions
                .filter { it.uri == oldUri }
                .forEach { permission ->
                    var flags = 0
                    if (permission.isReadPermission) {
                        flags = flags or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    }
                    if (permission.isWritePermission) {
                        flags = flags or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    }
                    if (flags != 0) {
                        try {
                            context.contentResolver.releasePersistableUriPermission(oldUri, flags)
                        } catch (e: SecurityException) {
                            Log.w("DownloadFolderSettings", "Could not release old folder access", e)
                        }
                    }
                }
        }

        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .apply {
                if (uri == null) remove(DOWNLOAD_FOLDER_KEY)
                else putString(DOWNLOAD_FOLDER_KEY, uri.toString())
            }
            .apply()
    }

    fun getDisplayName(context: Context, treeUri: Uri): String {
        val documentId = DocumentsContract.getTreeDocumentId(treeUri)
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
