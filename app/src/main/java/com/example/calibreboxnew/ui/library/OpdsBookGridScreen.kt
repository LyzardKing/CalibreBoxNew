package com.example.calibreboxnew.ui.library

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.example.calibreboxnew.cache.CoverCacheHelper
import com.example.calibreboxnew.opds.OpdsBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpdsBookGridScreen(
    libraryId: String,
    books: List<OpdsBook>,
    gridState: LazyGridState,
    isRefreshing: Boolean,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    onLoadDetails: suspend (OpdsBook) -> OpdsBook,
    onBookSelected: (OpdsBook) -> Unit,
    onError: (String) -> Unit,
    onRefresh: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var loadingDetails by remember { mutableStateOf(false) }

    LaunchedEffect(gridState, books.size, canLoadMore, isLoadingMore) {
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        }.distinctUntilChanged().collectLatest { lastVisibleIndex ->
            if (canLoadMore && !isLoadingMore &&
                (books.isEmpty() || lastVisibleIndex >= books.size - 6)
            ) {
                onLoadMore()
            }
        }
    }

    if (books.isEmpty() && !isRefreshing && !canLoadMore) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No books found in this OPDS catalog.")
        }
        return
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh
    ) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 120.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(books, key = { "${libraryId}_${it.id}" }) { book ->
                OpdsBookCoverItem(
                    libraryId = libraryId,
                    book = book,
                    onClick = {
                        if (book.detailsUrl.isNullOrBlank()) {
                            onBookSelected(book)
                        } else if (!loadingDetails) {
                            loadingDetails = true
                            scope.launch {
                                try {
                                    onBookSelected(onLoadDetails(book))
                                } catch (e: IOException) {
                                    onError(e.message ?: "Could not load book details")
                                } finally {
                                    loadingDetails = false
                                }
                            }
                        }
                    }
                )
            }
        }
        if (isLoadingMore || loadingDetails) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp)
                    .size(32.dp)
            )
        }
    }
}

@Composable
private fun OpdsBookCoverItem(
    libraryId: String,
    book: OpdsBook,
    onClick: () -> Unit
) {
    var bitmap by remember(libraryId, book.id, book.coverUrl) {
        mutableStateOf<Bitmap?>(null)
    }
    val context = LocalContext.current

    LaunchedEffect(libraryId, book.id, book.coverUrl) {
        val coverUrl = book.coverUrl ?: return@LaunchedEffect
        try {
            bitmap = CoverCacheHelper.getOrLoadCover(
                context = context,
                libraryId = libraryId,
                bookId = book.id
            ) {
                loadCoverBytes(coverUrl)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w("OpdsBookCoverItem", "Unable to load cover for '${book.title}'", e)
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
    ) {
        Card(
            modifier = Modifier
                .width(120.dp)
                .height(180.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = book.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        Icons.Default.Book,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        book.authors.takeIf { it.isNotEmpty() }?.let { authors ->
            Text(
                text = authors.joinToString(", "),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private suspend fun loadCoverBytes(coverUrl: String): ByteArray = withContext(Dispatchers.IO) {
    if (coverUrl.startsWith("data:image/", ignoreCase = true)) {
        val separator = coverUrl.indexOf(',')
        if (separator < 0) throw IOException("Invalid inline OPDS cover")
        val header = coverUrl.substring(0, separator)
        val content = coverUrl.substring(separator + 1)
        return@withContext try {
            if (header.contains(";base64", ignoreCase = true)) {
                Base64.decode(content, Base64.DEFAULT)
            } else {
                content.toByteArray()
            }
        } catch (e: IllegalArgumentException) {
            throw IOException("Invalid inline OPDS cover data", e)
        }
    }

    val connection = URL(coverUrl).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", "CalibreBoxNew/1.0")
        if (connection.responseCode !in 200..299) {
            throw IOException("Cover server returned HTTP ${connection.responseCode}")
        }
        connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var totalBytes = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                totalBytes += count
                if (totalBytes > MAX_COVER_BYTES) {
                    throw IOException("OPDS cover exceeds the 8 MB size limit")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    } finally {
        connection.disconnect()
    }
}

private const val MAX_COVER_BYTES = 8 * 1024 * 1024
