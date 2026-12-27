package com.example.calibreboxnew.cache

import com.example.calibreboxnew.model.Library

fun dropboxCoverPath(library: Library, bookPath: String): String =
    if (library.sharedLinkUrl != null) {
        "${bookPath.trim('/')}/cover.jpg"
    } else {
        "/${library.dropboxPath.trim('/')}/${bookPath.trim('/')}/cover.jpg".replace("//", "/")
    }

/** Coil model for a cover fetched from Dropbox. */
data class DropboxCover(
    val libraryId: String,
    val path: String,
    val sharedLinkUrl: String?
) {
    val cacheKey: String = buildString {
        append("dropbox-cover:")
        append(libraryId)
        append(':')
        append(path)
        if (sharedLinkUrl != null) {
            append(':')
            append(sharedLinkUrl)
        }
    }
}
