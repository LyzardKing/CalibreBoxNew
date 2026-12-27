package com.example.calibreboxnew

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.calibreboxnew.cache.CacheCleanupWorker
import com.example.calibreboxnew.cache.CoverCacheWorker
import com.example.calibreboxnew.features.kobo.KoboSender
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import com.example.calibreboxnew.cache.DropboxCoverFetcherFactory
import com.example.calibreboxnew.cache.DropboxCoverKeyer
import com.example.calibreboxnew.data.auth.CredentialStore
import com.example.calibreboxnew.data.auth.DropboxApi
import com.example.calibreboxnew.data.auth.DropboxSession
import com.example.calibreboxnew.data.auth.KeystoreCredentialCipher
import com.example.calibreboxnew.data.auth.SharedPreferencesKeyValueStore
import com.example.calibreboxnew.data.download.DownloadPerformer
import com.example.calibreboxnew.data.download.DownloadRepository
import com.example.calibreboxnew.data.download.DownloadStore
import com.example.calibreboxnew.data.library.CalibreLibraryRepository
import com.example.calibreboxnew.data.library.LibraryDatabase
import com.example.calibreboxnew.data.network.NetworkMonitor
import com.example.calibreboxnew.data.settings.SettingsRepository
import com.example.calibreboxnew.opds.OpdsCatalogRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class CalibreBoxApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        SingletonImageLoader.setSafe { container.coverImageLoader }
    }
}

class AppContainer(private val context: Application) {

    val appContext: Context = context.applicationContext
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val dataStore = PreferenceDataStoreFactory.create(
        migrations = listOf(
            SharedPreferencesMigration(context, LEGACY_LIBRARY_PREFS),
            SharedPreferencesMigration(context, LEGACY_SETTINGS_PREFS)
        ),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        produceFile = { context.preferencesDataStoreFile("settings") }
    )

    val settingsRepository = SettingsRepository(dataStore)

    val networkMonitor = NetworkMonitor(context)

    private val credentialStore = CredentialStore(
        secureStore = SharedPreferencesKeyValueStore(
            context.getSharedPreferences(CredentialStore.SECURE_PREFS_NAME, Context.MODE_PRIVATE)
        ),
        legacyStore = SharedPreferencesKeyValueStore(
            context.getSharedPreferences(CredentialStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        ),
        cipher = KeystoreCredentialCipher()
    )

    val dropboxSession = DropboxSession(credentialStore)
    val dropboxApi = DropboxApi(dropboxSession)
    val koboSender = KoboSender(dropboxApi)

    val coverImageLoader: ImageLoader = ImageLoader.Builder(context)
        .components {
            add(DropboxCoverKeyer())
            add(DropboxCoverFetcherFactory(dropboxApi))
        }
        .diskCache {
            DiskCache.Builder()
                .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                .maxSizePercent(0.05)
                .build()
        }
        .build()

    private val workManager: WorkManager = WorkManager.getInstance(context)
    private val downloadStore = DownloadStore(context)
    val downloadRepository = DownloadRepository(
        context = context,
        workManager = workManager,
        store = downloadStore,
        scope = applicationScope
    )
    val downloadPerformer = DownloadPerformer(
        context = context,
        dropboxApi = dropboxApi,
        settingsRepository = settingsRepository,
        store = downloadStore
    )

    private val calibreRepositories = ConcurrentHashMap<String, CalibreLibraryRepository>()
    private val opdsRepositories = ConcurrentHashMap<String, OpdsCatalogRepository>()

    init {
        applicationScope.launch {
            settingsRepository.migrateLegacyData()
        }
        applicationScope.launch {
            dropboxSession.restore()
        }
        workManager.enqueueUniquePeriodicWork(
            "CacheCleanup",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CacheCleanupWorker>(24, java.util.concurrent.TimeUnit.HOURS).build()
        )
    }

    fun enqueueCoverCache(libraryId: String, replace: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<CoverCacheWorker>()
            .setInputData(workDataOf(CoverCacheWorker.KEY_LIBRARY_ID to libraryId))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        workManager.enqueueUniqueWork(
            "cover-cache-$libraryId",
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun calibreRepository(libraryId: String): CalibreLibraryRepository =
        calibreRepositories.getOrPut(libraryId) {
            CalibreLibraryRepository(
                context = context,
                libraryId = libraryId,
                dropboxApi = dropboxApi,
                networkMonitor = networkMonitor,
                settingsRepository = settingsRepository
            )
        }

    fun opdsRepository(libraryId: String): OpdsCatalogRepository =
        opdsRepositories.getOrPut(libraryId) {
            OpdsCatalogRepository(context, libraryId)
        }

    /** Downloads and validates metadata.db without keeping it, for add/edit library validation. */
    suspend fun validateDropboxLibrary(path: String, sharedLinkUrl: String?): Result<Unit> {
        val temp = File(context.cacheDir, "library_validation_${System.nanoTime()}.db")
        temp.parentFile?.mkdirs()
        return try {
            temp.outputStream().use { output ->
                if (sharedLinkUrl != null) {
                    dropboxApi.downloadSharedFile(sharedLinkUrl, "metadata.db", output)
                } else {
                    val remotePath = "/${path.trim('/')}/metadata.db".replace("//", "/")
                    dropboxApi.downloadFile(remotePath, output)
                }
            }
            val valid = withContextIo { LibraryDatabase.validate(temp) }
            if (valid) Result.success(Unit)
            else Result.failure(IllegalStateException("The library database is invalid or incomplete."))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val raw = e.message.orEmpty()
            val message = when {
                raw.contains("not_found", ignoreCase = true) ->
                    "Library not found. Please check the path."
                raw.contains("insufficient_permissions", ignoreCase = true) ||
                    raw.contains("access_error", ignoreCase = true) ->
                    "Permission denied. Make sure the library is shared with you."
                raw.contains("Not signed in", ignoreCase = true) ->
                    "Please sign in to Dropbox first."
                sharedLinkUrl != null ->
                    "Failed to access the shared library. The link may be invalid or expired."
                raw.isNotBlank() -> raw
                else -> "Failed to access library."
            }
            Result.failure(IllegalStateException(message, e))
        } finally {
            temp.delete()
        }
    }

    suspend fun deleteLibraryData(libraryId: String) {
        val calibre = calibreRepositories.remove(libraryId)
        calibre?.deleteLocalData() ?: run {
            LibraryDatabase(context, libraryId).deleteLocalFiles()
        }
        opdsRepositories.remove(libraryId)?.let { repository ->
            runCatching { repository.close() }
            context.getDatabasePath("opds_catalog_$libraryId.db").delete()
        }
        downloadStore.deleteAll(libraryId)
        downloadRepository.refreshDownloaded()
    }

    /** Signs out and removes Dropbox library definitions plus their local-only data. */
    suspend fun logoutDropbox() {
        dropboxSession.logout()
        com.dropbox.core.android.AuthActivity.result = null
        val dropboxLibraries = settingsRepository.getLibrariesSnapshot()
            .filter { it.sourceType == com.example.calibreboxnew.model.LibrarySourceType.DROPBOX }
        dropboxLibraries.forEach { library ->
            settingsRepository.removeLibrary(library.id)
            settingsRepository.removeLibraryMetadata(library.id)
            deleteLibraryData(library.id)
        }
        context.cacheDir.resolve("books").deleteRecursively()
        coverImageLoader.memoryCache?.clear()
        coverImageLoader.diskCache?.clear()
        File(context.cacheDir, "covers").deleteRecursively()
    }

    private suspend fun <T> withContextIo(block: () -> T): T =
        kotlinx.coroutines.withContext(Dispatchers.IO) { block() }

    private companion object {
        const val LEGACY_LIBRARY_PREFS = "CalibreBoxPrefs"
        const val LEGACY_SETTINGS_PREFS = "app_settings"
    }
}
