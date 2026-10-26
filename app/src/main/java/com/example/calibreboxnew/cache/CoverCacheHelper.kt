package com.example.calibreboxnew.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

object CoverCacheHelper {

    private const val TARGET_WIDTH = 360
    private const val TARGET_HEIGHT = 540
    private val foregroundDownloads = AtomicInteger()
    private val coverLocks = ConcurrentHashMap<String, Mutex>()
    private val memoryCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun getCacheDir(context: Context, libraryId: String): File {
        // Create a library-specific subdirectory for covers
        val cacheDir = File(context.cacheDir, "covers/$libraryId")
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
            Log.d("CoverCacheHelper", "Created cover cache directory at: ${cacheDir.absolutePath}")
        }
        return cacheDir
    }

    fun clearCache(context: Context, libraryId: String? = null) {
        memoryCache.evictAll()
        val cacheDir = if (libraryId != null) {
            File(context.cacheDir, "covers/$libraryId")
        } else {
            File(context.cacheDir, "covers")
        }
        if (cacheDir.exists()) {
            try {
                cacheDir.deleteRecursively()
                Log.d("CoverCacheHelper", "Cleared cover cache at: ${cacheDir.absolutePath}")
            } catch (e: Exception) {
                Log.e("CoverCacheHelper", "Failed to clear cover cache", e)
            }
        }
    }

    private fun getCoverFile(context: Context, libraryId: String, bookId: Long): File {
        return File(getCacheDir(context, libraryId), "$bookId.jpg")
    }

    suspend fun getOrLoadCover(
        context: Context,
        libraryId: String,
        bookId: Long,
        isBackground: Boolean = false,
        download: suspend () -> ByteArray
    ): Bitmap? {
        val key = "$libraryId/$bookId"
        memoryCache.get(key)?.let { return it }

        val coverLock = coverLocks.computeIfAbsent(key) { Mutex() }
        coverLock.lock()
        var foregroundDownloadStarted = false
        try {
            memoryCache.get(key)?.let { return it }
            val file = withContext(Dispatchers.IO) {
                getCoverFile(context, libraryId, bookId)
            }
            val cachedBitmap = withContext(Dispatchers.IO) {
                if (file.exists() && file.length() > 0L) decodeSampledFile(file) else null
            }
            if (cachedBitmap != null) {
                memoryCache.put(key, cachedBitmap)
                return cachedBitmap
            }

            if (isBackground) {
                waitForForegroundDownloads()
            } else {
                foregroundDownloads.incrementAndGet()
                foregroundDownloadStarted = true
            }
            val imageBytes = download()
            if (imageBytes.isEmpty()) return null

            val bitmap = withContext(Dispatchers.IO) {
                val decoded = decodeSampledBytes(imageBytes) ?: return@withContext null
                FileOutputStream(file).use { it.write(imageBytes) }
                decoded
            }
            if (bitmap != null) {
                memoryCache.put(key, bitmap)
            }
            return bitmap
        } finally {
            if (foregroundDownloadStarted) foregroundDownloads.decrementAndGet()
            coverLock.unlock()
        }
    }

    private suspend fun waitForForegroundDownloads() {
        while (foregroundDownloads.get() > 0) {
            delay(50)
        }
    }

    private fun decodeSampledFile(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private fun decodeSampledBytes(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sampleSize = 1
        while (width / (sampleSize * 2) >= TARGET_WIDTH &&
            height / (sampleSize * 2) >= TARGET_HEIGHT
        ) {
            sampleSize *= 2
        }
        return sampleSize
    }
}
