package com.example.calibreboxnew.data.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Schedules downloads through WorkManager (network-aware, survives process death) and
 * exposes their state plus persisted "downloaded" records for offline opening.
 */
class DownloadRepository(
    private val context: Context,
    private val workManager: WorkManager,
    private val store: DownloadStore,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()
    private val _downloadedRefresh = MutableStateFlow(0)
    private val collectors = mutableMapOf<String, Job>()

    init {
        scope.launch {
            val active = workManager.getWorkInfosByTagFlow(DOWNLOAD_TAG_ALL).first()
            val restored = active.mapNotNull { info ->
                val key = info.tags.firstOrNull { it.startsWith(TAG_PREFIX) }?.removePrefix(TAG_PREFIX)
                    ?: return@mapNotNull null
                val state = when (info.state) {
                    WorkInfo.State.RUNNING -> DownloadState.Running
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> DownloadState.Queued
                    else -> return@mapNotNull null
                }
                key to state
            }.toMap()
            if (restored.isNotEmpty()) {
                _states.update { restored + it }
                active.forEach { info ->
                    val key = info.tags.firstOrNull { it.startsWith(TAG_PREFIX) }?.removePrefix(TAG_PREFIX)
                    if (key != null) observeWork(key, info.id)
                }
            }
        }
    }

    fun enqueue(request: DownloadRequest) {
        val key = downloadKey(request.libraryId, request.bookKey, request.format)
        val current = _states.value[key]
        if (current == DownloadState.Queued || current == DownloadState.Running) return

        val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(request.toInputData())
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(DOWNLOAD_TAG_ALL)
            .addTag(TAG_PREFIX + key)
            .build()
        workManager.enqueueUniqueWork(downloadWorkName(key), ExistingWorkPolicy.REPLACE, workRequest)
        _states.update { it + (key to DownloadState.Queued) }
        observeWork(key, workRequest.id)
    }

    fun stateFor(libraryId: String, bookKey: String, format: String): Flow<DownloadState?> =
        _states.map { it[downloadKey(libraryId, bookKey, format)] }.distinctUntilChanged()

    fun observeDownloaded(libraryId: String, bookKey: String): Flow<List<DownloadedFile>> =
        combine(_downloadedRefresh, _states) { _, _ -> Unit }
            .mapLatest { withContext(ioDispatcher) { store.getAll(libraryId, bookKey) } }
            .distinctUntilChanged()

    suspend fun getDownloaded(libraryId: String, bookKey: String): List<DownloadedFile> =
        withContext(ioDispatcher) { store.getAll(libraryId, bookKey) }

    fun refreshDownloaded() {
        _downloadedRefresh.update { it + 1 }
    }

    suspend fun clearDownloaded(libraryId: String? = null) = withContext(ioDispatcher) {
        store.deleteAll(libraryId)
        _downloadedRefresh.update { it + 1 }
    }

    private fun observeWork(key: String, workId: java.util.UUID) {
        collectors.remove(key)?.cancel()
        collectors[key] = scope.launch {
            workManager.getWorkInfoByIdFlow(workId).collect { info ->
                if (info == null) return@collect
                when (info.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                        _states.update { it + (key to DownloadState.Queued) }
                    WorkInfo.State.RUNNING ->
                        _states.update { it + (key to DownloadState.Running) }
                    WorkInfo.State.SUCCEEDED -> {
                        val uri = info.outputData.getString(DownloadRequest.KEY_URI).orEmpty()
                        _states.update { it + (key to DownloadState.Completed(uri)) }
                        _downloadedRefresh.update { it + 1 }
                    }
                    WorkInfo.State.FAILED -> {
                        val message = info.outputData.getString(DownloadRequest.KEY_ERROR)
                            ?: "Download failed."
                        _states.update { it + (key to DownloadState.Failed(message)) }
                    }
                    WorkInfo.State.CANCELLED ->
                        _states.update { it - key }
                }
            }
        }
    }

    private companion object {
        const val TAG_PREFIX = "download-tag:"
    }
}
