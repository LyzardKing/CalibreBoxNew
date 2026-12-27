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
import com.example.calibreboxnew.ui.viewmodel.OpdsBookDetailsViewModel

@Composable
fun OpdsBookDetailsScreen(
    viewModel: OpdsBookDetailsViewModel,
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
                    state.errorMessage?.let { message ->
                        add("Status" to message)
                    }
                    book.metadata.entries.forEach { (key, values) ->
                        val label = metadataLabel(key)
                        if (label.equals("Id", true) || label.equals("Title", true) ||
                            label.equals("Creator", true) || label.equals("Author", true)
                        ) {
                            return@forEach
                        }
                        val value = values.filter(String::isNotBlank).joinToString(", ")
                        if (value.isNotBlank() && none { it.first.equals(label, ignoreCase = true) }) {
                            add(label to value)
                        }
                    }
                }.take(12)
                BookDetailsContent(
                    title = book.title,
                    authors = book.authors,
                    coverModel = book.coverUrl,
                    descriptionHtml = book.description,
                    metadata = metadata,
                    tags = emptyList(),
                    formats = state.formats,
                    sendingKoboFormat = null,
                    onReadFormat = viewModel::readFormat,
                    onDownload = viewModel::download,
                    onOpenWith = viewModel::openWith,
                    onShare = viewModel::share,
                    onKobo = null,
                    modifier = Modifier.padding(padding)
                )
            }
        }
    }
}

private fun metadataLabel(key: String): String {
    val raw = when {
        key.contains('#') -> key.substringAfterLast('#')
        key.contains('/') -> key.substringAfterLast('/')
        key.contains(':') -> key.substringAfterLast(':')
        else -> key
    }
    return raw.replaceFirstChar { it.uppercase() }
}
