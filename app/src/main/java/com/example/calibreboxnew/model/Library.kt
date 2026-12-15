package com.example.calibreboxnew.model

import kotlinx.serialization.Serializable

@Serializable
enum class LibrarySourceType {
    DROPBOX,
    OPDS
}

/**
 * Represents a Calibre library and the source used to access it.
 * 
 * @property id Unique identifier for the library
 * @property name Display name of the library
 * @property dropboxPath Path to the library folder in Dropbox (e.g., "/Calibre Library")
 * @property sourceType Backend used to access the library
 * @property opdsUrl OPDS catalog URL when [sourceType] is [LibrarySourceType.OPDS]
 * @property isDefault Whether this is the default/primary library
 * @property sharedLinkUrl Optional shared link URL for accessing the library without authentication
 */
@Serializable
data class Library(
    val id: String,
    val name: String,
    val dropboxPath: String,
    val sourceType: LibrarySourceType = LibrarySourceType.DROPBOX,
    val opdsUrl: String? = null,
    val isDefault: Boolean = false,
    val sharedLinkUrl: String? = null
) {
    companion object {
        /**
         * Extracts a display name from a Dropbox path.
         * E.g., "/My Books/Calibre" -> "Calibre"
         */
        fun getDisplayNameFromPath(path: String): String {
            return path.trimEnd('/').substringAfterLast('/').ifEmpty { "Library" }
        }
    }
}
