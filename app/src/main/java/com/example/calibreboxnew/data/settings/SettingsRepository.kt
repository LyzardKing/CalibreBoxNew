package com.example.calibreboxnew.data.settings

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.calibreboxnew.model.Library
import com.example.calibreboxnew.model.LibrarySourceType
import com.example.calibreboxnew.model.SortOrder
import com.example.calibreboxnew.model.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID

data class LibrarySyncMetadata(
    val contentHash: String? = null,
    val lastSyncedAt: Long = 0L,
    val lastCheckedAt: Long = 0L
)

/**
 * Single source of truth for user settings and configured libraries (DataStore).
 * Replaces the old SharedPreferences repositories and static helper objects.
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val LIBRARIES = stringPreferencesKey("libraries")
        val CURRENT_LIBRARY_ID = stringPreferencesKey("current_library_id")
        val LEGACY_CALIBRE_PATH = stringPreferencesKey("calibre_library_path")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DOWNLOAD_FOLDER_URI = stringPreferencesKey("download_folder_uri")
        val SORT_ORDER = stringPreferencesKey("sort_order")
        fun syncHash(libraryId: String) = stringPreferencesKey("sync_hash_$libraryId")
        fun syncLastSynced(libraryId: String) = longPreferencesKey("sync_last_synced_$libraryId")
        fun syncLastChecked(libraryId: String) = longPreferencesKey("sync_last_checked_$libraryId")
        fun searchQuery(libraryId: String) = stringPreferencesKey("search_query_$libraryId")
    }

    val libraries: Flow<List<Library>> = dataStore.data
        .map { decodeLibraries(it[Keys.LIBRARIES]) }
        .distinctUntilChanged()

    val currentLibrary: Flow<Library?> = combine(
        libraries,
        dataStore.data.map { it[Keys.CURRENT_LIBRARY_ID] }.distinctUntilChanged()
    ) { allLibraries, currentId ->
        allLibraries.firstOrNull { it.id == currentId }
            ?: allLibraries.firstOrNull { it.isDefault }
            ?: allLibraries.firstOrNull()
    }.distinctUntilChanged()

    val themeMode: Flow<ThemeMode> = dataStore.data
        .map { prefs ->
            prefs[Keys.THEME_MODE]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
                ?: ThemeMode.SYSTEM
        }
        .distinctUntilChanged()

    val downloadFolderUri: Flow<String?> = dataStore.data
        .map { it[Keys.DOWNLOAD_FOLDER_URI] }
        .distinctUntilChanged()

    val sortOrder: Flow<SortOrder> = dataStore.data
        .map { prefs ->
            prefs[Keys.SORT_ORDER]?.let { name -> SortOrder.entries.firstOrNull { it.name == name } }
                ?: SortOrder.RECENTLY_ADDED
        }
        .distinctUntilChanged()

    suspend fun migrateLegacyData() = withContext(ioDispatcher) {
        dataStore.edit { prefs ->
            if (prefs[Keys.LIBRARIES] == null) {
                val legacyPath = prefs[Keys.LEGACY_CALIBRE_PATH]
                if (!legacyPath.isNullOrBlank()) {
                    val library = Library(
                        id = UUID.randomUUID().toString(),
                        name = Library.getDisplayNameFromPath(legacyPath),
                        dropboxPath = legacyPath,
                        isDefault = true
                    )
                    prefs[Keys.LIBRARIES] = json.encodeToString(listOf(library))
                    prefs[Keys.CURRENT_LIBRARY_ID] = library.id
                    Log.i(TAG, "Migrated legacy library path to DataStore.")
                }
            }
            prefs.remove(Keys.LEGACY_CALIBRE_PATH)
        }
    }

    suspend fun getLibrariesSnapshot(): List<Library> =
        decodeLibraries(dataStore.data.first()[Keys.LIBRARIES])

    suspend fun getLibrary(libraryId: String): Library? =
        getLibrariesSnapshot().firstOrNull { it.id == libraryId }

    suspend fun addLibrary(library: Library): Boolean {
        var added = false
        dataStore.edit { prefs ->
            val existing = decodeLibraries(prefs[Keys.LIBRARIES])
            if (existing.any { it.sameSourceAs(library) }) return@edit
            val libraryToAdd = if (existing.isEmpty()) {
                library.copy(isDefault = true)
            } else {
                library.copy(isDefault = false)
            }
            val updated = existing + libraryToAdd
            prefs[Keys.LIBRARIES] = json.encodeToString(updated)
            if (updated.size == 1) {
                prefs[Keys.CURRENT_LIBRARY_ID] = libraryToAdd.id
            }
            added = true
        }
        return added
    }

    suspend fun updateLibrary(library: Library): Boolean {
        var updated = false
        dataStore.edit { prefs ->
            val existing = decodeLibraries(prefs[Keys.LIBRARIES]).toMutableList()
            val index = existing.indexOfFirst { it.id == library.id }
            if (index == -1) return@edit
            if (library.isDefault) {
                for (i in existing.indices) {
                    existing[i] = existing[i].copy(isDefault = existing[i].id == library.id)
                }
            }
            existing[index] = library
            if (!library.isDefault && existing.none { it.isDefault }) {
                val fallbackIndex = existing.indexOfFirst { it.id != library.id }.takeIf { it >= 0 } ?: index
                existing[fallbackIndex] = existing[fallbackIndex].copy(isDefault = true)
            }
            prefs[Keys.LIBRARIES] = json.encodeToString(existing)
            updated = true
        }
        return updated
    }

    suspend fun removeLibrary(libraryId: String): Boolean {
        var removed = false
        dataStore.edit { prefs ->
            val existing = decodeLibraries(prefs[Keys.LIBRARIES]).toMutableList()
            if (!existing.removeAll { it.id == libraryId }) return@edit
            if (existing.isNotEmpty() && existing.none { it.isDefault }) {
                existing[0] = existing[0].copy(isDefault = true)
            }
            prefs[Keys.LIBRARIES] = json.encodeToString(existing)
            if (prefs[Keys.CURRENT_LIBRARY_ID] == libraryId) {
                val next = existing.firstOrNull { it.isDefault } ?: existing.firstOrNull()
                if (next != null) prefs[Keys.CURRENT_LIBRARY_ID] = next.id else prefs.remove(Keys.CURRENT_LIBRARY_ID)
            }
            removed = true
        }
        return removed
    }

    suspend fun setCurrentLibraryId(libraryId: String) {
        dataStore.edit { it[Keys.CURRENT_LIBRARY_ID] = libraryId }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setSortOrder(order: SortOrder) {
        dataStore.edit { it[Keys.SORT_ORDER] = order.name }
    }

    suspend fun setDownloadFolderUri(uri: String?) {
        dataStore.edit { prefs ->
            if (uri == null) prefs.remove(Keys.DOWNLOAD_FOLDER_URI) else prefs[Keys.DOWNLOAD_FOLDER_URI] = uri
        }
    }

    suspend fun getDownloadFolderUri(): String? = dataStore.data.first()[Keys.DOWNLOAD_FOLDER_URI]

    suspend fun getSearchQuery(libraryId: String): String =
        dataStore.data.first()[Keys.searchQuery(libraryId)].orEmpty()

    suspend fun setSearchQuery(libraryId: String, query: String) {
        dataStore.edit { prefs ->
            if (query.isBlank()) prefs.remove(Keys.searchQuery(libraryId))
            else prefs[Keys.searchQuery(libraryId)] = query
        }
    }

    suspend fun getSyncMetadata(libraryId: String): LibrarySyncMetadata {
        val prefs = dataStore.data.first()
        return LibrarySyncMetadata(
            contentHash = prefs[Keys.syncHash(libraryId)],
            lastSyncedAt = prefs[Keys.syncLastSynced(libraryId)] ?: 0L,
            lastCheckedAt = prefs[Keys.syncLastChecked(libraryId)] ?: 0L
        )
    }

    suspend fun saveSyncMetadata(libraryId: String, metadata: LibrarySyncMetadata) {
        dataStore.edit { prefs ->
            val hash = metadata.contentHash
            if (hash == null) prefs.remove(Keys.syncHash(libraryId)) else prefs[Keys.syncHash(libraryId)] = hash
            prefs[Keys.syncLastSynced(libraryId)] = metadata.lastSyncedAt
            prefs[Keys.syncLastChecked(libraryId)] = metadata.lastCheckedAt
        }
    }

    suspend fun removeLibraryMetadata(libraryId: String) {
        dataStore.edit { prefs ->
            prefs.remove(Keys.syncHash(libraryId))
            prefs.remove(Keys.syncLastSynced(libraryId))
            prefs.remove(Keys.syncLastChecked(libraryId))
            prefs.remove(Keys.searchQuery(libraryId))
        }
    }

    private fun decodeLibraries(raw: String?): List<Library> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString<List<Library>>(raw)
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing libraries", e)
            emptyList()
        }
    }

    private fun Library.sameSourceAs(other: Library): Boolean = when (sourceType) {
        LibrarySourceType.DROPBOX -> other.sourceType == LibrarySourceType.DROPBOX && other.dropboxPath == dropboxPath
        LibrarySourceType.OPDS -> other.sourceType == LibrarySourceType.OPDS && other.opdsUrl == opdsUrl
    }

    private companion object {
        const val TAG = "SettingsRepository"
    }
}
