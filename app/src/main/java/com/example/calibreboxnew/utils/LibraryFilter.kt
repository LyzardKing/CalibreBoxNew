package com.example.calibreboxnew.utils

import com.example.calibreboxnew.model.BookListItem
import com.example.calibreboxnew.model.SortOrder
import com.example.calibreboxnew.opds.OpdsBook

fun sortAndFilterBooks(
    books: List<BookListItem>,
    sortOrder: SortOrder,
    searchQuery: String
): List<BookListItem> {
    val sorted = when (sortOrder) {
        SortOrder.TITLE -> books.sortedBy { it.title.normalizeForSearch() }
        SortOrder.AUTHOR -> books.sortedWith(
            compareBy(nullsLast()) { it.authors.firstOrNull()?.normalizeForSearch() }
        )
        SortOrder.RECENTLY_ADDED -> books.sortedByDescending { it.id }
    }
    if (searchQuery.isBlank()) return sorted
    return sorted.filter { book ->
        matchesBookSearch(
            query = searchQuery,
            title = book.title,
            authors = book.authors.joinToString(" "),
            description = book.description,
            languages = book.languages,
            formats = book.formats
        )
    }
}

fun sortOpdsBooks(books: List<OpdsBook>, sortOrder: SortOrder): List<OpdsBook> = when (sortOrder) {
    SortOrder.TITLE -> books.sortedBy { it.title.normalizeForSearch() }
    SortOrder.AUTHOR -> books.sortedBy { it.authors.firstOrNull()?.normalizeForSearch().orEmpty() }
    SortOrder.RECENTLY_ADDED -> books
}

fun filterOpdsBooksLocally(books: List<OpdsBook>, searchQuery: String): List<OpdsBook> {
    if (searchQuery.isBlank()) return books
    return books.filter { book ->
        matchesBookSearch(
            query = searchQuery,
            title = book.title,
            authors = book.authors.joinToString(" "),
            description = book.description,
            languages = book.searchLanguages(),
            formats = book.searchFormats()
        )
    }
}

fun OpdsBook.searchLanguages(): List<String> =
    metadata.entries
        .filter { it.key.contains("language", ignoreCase = true) }
        .flatMap { it.value }
        .flatMap { listOf(it, calibreLanguageName(it)) }

fun OpdsBook.searchFormats(): List<String> =
    acquisitions.flatMap { link ->
        val mime = link.type?.substringBefore(';')?.substringAfterLast('/')?.takeIf(String::isNotBlank)
        val extension = link.href.substringBefore('?').substringAfterLast('/').substringAfterLast('.')
            .takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
        listOfNotNull(link.title, mime, extension)
    }.distinct()
