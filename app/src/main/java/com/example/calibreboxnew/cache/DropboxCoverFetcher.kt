package com.example.calibreboxnew.cache

import android.util.Log
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.example.calibreboxnew.data.auth.DropboxApi
import kotlinx.coroutines.CancellationException
import okio.Buffer

class DropboxCoverKeyer : Keyer<DropboxCover> {
    override fun key(data: DropboxCover, options: Options): String = data.cacheKey
}

class DropboxCoverFetcherFactory(
    private val dropboxApi: DropboxApi
) : Fetcher.Factory<DropboxCover> {
    override fun create(
        data: DropboxCover,
        options: Options,
        imageLoader: ImageLoader
    ): Fetcher = DropboxCoverFetcher(data, dropboxApi, options)
}

private class DropboxCoverFetcher(
    private val data: DropboxCover,
    private val dropboxApi: DropboxApi,
    private val options: Options
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val bytes = try {
            dropboxApi.downloadThumbnailBytes(data.path, data.sharedLinkUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch cover '${data.path}'", e)
            return null
        }
        if (bytes.isEmpty()) return null
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), options.fileSystem),
            mimeType = "image/jpeg",
            dataSource = DataSource.NETWORK
        )
    }

    private companion object {
        const val TAG = "DropboxCoverFetcher"
    }
}
