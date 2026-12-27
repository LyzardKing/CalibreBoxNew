package com.example.calibreboxnew.ui.book

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.calibreboxnew.cache.DropboxCover
import com.example.calibreboxnew.cache.dropboxCoverPath
import com.example.calibreboxnew.ui.viewmodel.BookDetailsViewModel
import com.example.calibreboxnew.utils.calibreLanguageName
import com.example.calibreboxnew.utils.formatCalibreDate
import com.example.calibreboxnew.utils.formatNumber

@Composable
fun DropboxBookDetailsScreen(
    viewModel: BookDetailsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is BookDetailsEvent.Open -> openUriWithChooser(context, event.uri, event.mimeType)
                is BookDetailsEvent.Share -> shareUriWithChooser(
                    context,
                    event.uri,
                    event.mimeType,
                    event.title
                )
                is BookDetailsEvent.Message -> Toast.makeText(context, event.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    BookDetailsScaffold(onBack = onBack) { padding ->
        val book = state.book
        val library = state.library
        when {
            state.isLoading -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            book == null -> BookDetailsErrorState(
                message = state.errorMessage ?: "Book details are unavailable.",
                modifier = Modifier.padding(padding)
            )
            else -> {
                val metadata = buildList {
                    book.series?.let { series ->
                        add(
                            "Series" to (book.seriesIndex?.let { "$series #${formatNumber(it)}" } ?: series)
                        )
                    }
                    book.publisher?.let { add("Publisher" to it) }
                    formatCalibreDate(book.published)?.let { add("Published" to it) }
                    formatCalibreDate(book.added)?.let { add("Added" to it) }
                    if (book.languages.isNotEmpty()) {
                        add(
                            "Languages" to book.languages
                                .map(::calibreLanguageName)
                                .distinct()
                                .joinToString(", ")
                        )
                    }
                    book.rating?.let { rating ->
                        val stars = (rating / 2).coerceIn(1, 5)
                        add("Rating" to "★".repeat(stars) + " (${rating.coerceAtMost(10)}/10)")
                    }
                    book.isbn?.let { add("ISBN" to it) }
                    book.identifiers
                        .filterNot { (type, value) ->
                            type.equals("isbn", ignoreCase = true) && value == book.isbn
                        }
                        .forEach { (type, value) ->
                            add(type.replaceFirstChar { it.uppercase() } to value)
                        }
                }
                val coverModel = if (book.hasCover && library != null) {
                    DropboxCover(
                        libraryId = library.id,
                        path = dropboxCoverPath(library, book.path),
                        sharedLinkUrl = library.sharedLinkUrl
                    )
                } else {
                    null
                }
                BookDetailsContent(
                    title = book.title,
                    authors = book.authors,
                    coverModel = coverModel,
                    descriptionHtml = book.descriptionHtml,
                    metadata = metadata,
                    tags = book.tags,
                    formats = state.formats,
                    sendingKoboFormat = state.sendingKoboFormat,
                    onReadFormat = viewModel::readFormat,
                    onDownload = viewModel::download,
                    onOpenWith = viewModel::openWith,
                    onShare = viewModel::share,
                    onKobo = viewModel::sendToKobo,
                    modifier = Modifier.padding(padding)
                )
            }
        }
    }
}
