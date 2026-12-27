package com.example.calibreboxnew.data.auth

import com.dropbox.core.DbxApiException
import com.dropbox.core.DbxException
import com.dropbox.core.v2.DbxClientV2
import com.dropbox.core.v2.files.FileMetadata
import com.dropbox.core.v2.files.GetMetadataErrorException
import com.dropbox.core.v2.files.Metadata
import com.dropbox.core.v2.files.PathOrLink
import com.dropbox.core.v2.files.SharedLinkFileInfo
import com.dropbox.core.v2.files.ThumbnailFormat
import com.dropbox.core.v2.files.ThumbnailMode
import com.dropbox.core.v2.files.ThumbnailSize
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class DropboxApiException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Typed Dropbox operations. Unlike the old helper, failures throw [DropboxApiException]
 * instead of returning null so callers can never mistake a failed download for success.
 */
class DropboxApi(
    private val session: DropboxSession,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    suspend fun listFolder(path: String): List<Metadata> = execute { client ->
        client.files().listFolder(path).entries
    }

    suspend fun copyFile(sourcePath: String, destPath: String): Boolean = execute { client ->
        client.files().copyV2(sourcePath, destPath) != null
    }

    suspend fun downloadFile(path: String, outputStream: OutputStream): FileMetadata = execute { client ->
        client.files().download(path).download(outputStream)
    }

    suspend fun downloadSharedFile(sharedLink: String, path: String, outputStream: OutputStream) =
        execute { client ->
            val cleanPath = path.trimStart('/')
            val downloader = client.sharing()
                .getSharedLinkFileBuilder(sharedLink)
                .withPath("/$cleanPath")
                .start()
                ?: throw DropboxApiException("Could not access the shared Dropbox link.")
            downloader.download(outputStream)
        }

    suspend fun downloadThumbnail(
        path: String,
        outputStream: OutputStream,
        sharedLink: String? = null
    ) = execute { client ->
        val resource = if (sharedLink != null) {
            PathOrLink.link(
                SharedLinkFileInfo.newBuilder(sharedLink)
                    .withPath("/${path.trimStart('/')}")
                    .build()
            )
        } else {
            PathOrLink.path(path)
        }
        client.files()
            .getThumbnailV2Builder(resource)
            .withFormat(ThumbnailFormat.JPEG)
            .withSize(ThumbnailSize.W480H320)
            .withMode(ThumbnailMode.BESTFIT)
            .start()
            .download(outputStream)
    }

    suspend fun downloadThumbnailBytes(path: String, sharedLink: String? = null): ByteArray {
        val output = ByteArrayOutputStream()
        downloadThumbnail(path, output, sharedLink)
        return output.toByteArray()
    }

    suspend fun getFileMetadata(path: String): FileMetadata? = try {
        execute { client -> client.files().getMetadata(path) as? FileMetadata }
    } catch (e: DropboxApiException) {
        val apiError = e.cause as? GetMetadataErrorException
        val notFound = apiError?.errorValue
            ?.takeIf { it.isPath }
            ?.pathValue
            ?.isNotFound == true
        if (notFound) {
            null
        } else {
            throw e
        }
    }

    private suspend fun <T> execute(block: (DbxClientV2) -> T): T {
        val client = session.client()
            ?: throw DropboxApiException("Not signed in to Dropbox.")
        try {
            return withContext(ioDispatcher) { block(client) }
        } catch (e: DbxException) {
            if (DropboxSession.isPermanentAuthFailure(e)) {
                session.markExpired()
                throw DropboxApiException("Dropbox session expired. Please sign in again.", e)
            }
            val message = (e as? DbxApiException)?.userMessage?.text?.takeIf(String::isNotBlank)
                ?: e.message?.takeIf(String::isNotBlank)
                ?: "Dropbox request failed."
            throw DropboxApiException(message, e)
        }
    }
}
