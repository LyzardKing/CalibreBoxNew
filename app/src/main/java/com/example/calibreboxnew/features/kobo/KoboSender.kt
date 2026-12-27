package com.example.calibreboxnew.features.kobo

import android.util.Log
import com.example.calibreboxnew.data.auth.DropboxApi

class KoboSender(private val dropboxApi: DropboxApi) {

    /**
     * Send to Kobo by copying the file within Dropbox into the Kobo app folder.
     */
    suspend fun sendToKobo(dropboxPath: String): Boolean = try {
        val fileNameWithExt = dropboxPath.substringAfterLast('/')
        val destPath = "/Apps/Rakuten Kobo/$fileNameWithExt"
        val copied = dropboxApi.copyFile(dropboxPath, destPath)
        if (copied) {
            Log.d("KoboSender", "Copied $fileNameWithExt to Dropbox $destPath")
        } else {
            Log.w("KoboSender", "Dropbox copy failed for $fileNameWithExt to $destPath")
        }
        copied
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Log.e("KoboSender", "Failed to send to Kobo via Dropbox copy", e)
        false
    }
}
