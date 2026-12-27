package com.example.calibreboxnew.data.download

import androidx.work.Data

sealed interface DownloadSource {
    data class Dropbox(val path: String, val sharedLinkUrl: String?) : DownloadSource
    data class Opds(val url: String) : DownloadSource
}

data class DownloadRequest(
    val libraryId: String,
    val bookKey: String,
    val format: String,
    val displayName: String,
    val mimeType: String,
    val source: DownloadSource
) {
    fun toInputData(): Data {
        val builder = Data.Builder()
            .putString(KEY_LIBRARY_ID, libraryId)
            .putString(KEY_BOOK_KEY, bookKey)
            .putString(KEY_FORMAT, format)
            .putString(KEY_DISPLAY_NAME, displayName)
            .putString(KEY_MIME_TYPE, mimeType)
        when (source) {
            is DownloadSource.Dropbox -> builder
                .putString(KEY_SOURCE_TYPE, SOURCE_DROPBOX)
                .putString(KEY_PATH, source.path)
                .putString(KEY_SHARED_LINK, source.sharedLinkUrl)
            is DownloadSource.Opds -> builder
                .putString(KEY_SOURCE_TYPE, SOURCE_OPDS)
                .putString(KEY_URL, source.url)
        }
        return builder.build()
    }

    companion object {
        const val KEY_LIBRARY_ID = "libraryId"
        const val KEY_BOOK_KEY = "bookKey"
        const val KEY_FORMAT = "format"
        const val KEY_DISPLAY_NAME = "displayName"
        const val KEY_MIME_TYPE = "mimeType"
        const val KEY_SOURCE_TYPE = "sourceType"
        const val KEY_PATH = "path"
        const val KEY_SHARED_LINK = "sharedLink"
        const val KEY_URL = "url"
        const val KEY_URI = "uri"
        const val KEY_ERROR = "error"
        private const val SOURCE_DROPBOX = "dropbox"
        private const val SOURCE_OPDS = "opds"

        fun fromInputData(data: Data): DownloadRequest? {
            val libraryId = data.getString(KEY_LIBRARY_ID) ?: return null
            val bookKey = data.getString(KEY_BOOK_KEY) ?: return null
            val format = data.getString(KEY_FORMAT) ?: return null
            val displayName = data.getString(KEY_DISPLAY_NAME) ?: return null
            val mimeType = data.getString(KEY_MIME_TYPE) ?: "application/octet-stream"
            val source = when (data.getString(KEY_SOURCE_TYPE)) {
                SOURCE_DROPBOX -> {
                    val path = data.getString(KEY_PATH) ?: return null
                    DownloadSource.Dropbox(path, data.getString(KEY_SHARED_LINK))
                }
                SOURCE_OPDS -> {
                    val url = data.getString(KEY_URL) ?: return null
                    DownloadSource.Opds(url)
                }
                else -> return null
            }
            return DownloadRequest(libraryId, bookKey, format, displayName, mimeType, source)
        }
    }
}

data class DownloadedFile(
    val libraryId: String,
    val bookKey: String,
    val format: String,
    val displayName: String,
    val uri: String,
    val savedAt: Long
)

sealed interface DownloadState {
    data object Queued : DownloadState
    data object Running : DownloadState
    data class Completed(val uri: String) : DownloadState
    data class Failed(val message: String) : DownloadState
}

fun downloadKey(libraryId: String, bookKey: String, format: String): String =
    "$libraryId|$bookKey|${format.uppercase()}"

fun downloadWorkName(key: String): String = "download:$key"

fun downloadWorkTag(key: String): String = "download-tag:$key"

const val DOWNLOAD_TAG_ALL = "downloads"
