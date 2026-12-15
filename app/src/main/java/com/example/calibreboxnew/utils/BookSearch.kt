package com.example.calibreboxnew.utils

private enum class SearchField {
    BASIC,
    TITLE,
    AUTHOR,
    LANGUAGE,
    FORMAT
}

private data class SearchTerm(
    val rawValue: String,
    val value: String,
    val field: SearchField
)

private data class SearchableBook(
    val title: String,
    val authors: String,
    val description: String,
    val languages: String,
    val formats: List<String>
)

fun matchesBookSearch(
    query: String,
    title: String,
    authors: String,
    description: String?,
    languages: List<String>,
    formats: List<String>
): Boolean {
    val terms = parseTerms(query)
    if (terms.isEmpty()) return true

    val book = SearchableBook(
        title = title.normalizeForSearch(),
        authors = authors.normalizeForSearch(),
        description = description.orEmpty().normalizeForSearch(),
        languages = languages.joinToString(" ").normalizeForSearch(),
        formats = formats.map(String::normalizeForSearch)
    )
    return terms.all { term ->
        when (term.field) {
            SearchField.BASIC ->
                book.title.contains(term.value) ||
                    book.authors.contains(term.value) ||
                    book.description.contains(term.value)
            SearchField.TITLE -> book.title.contains(term.value)
            SearchField.AUTHOR -> book.authors.contains(term.value)
            SearchField.LANGUAGE -> book.languages.contains(term.value)
            SearchField.FORMAT -> book.formats.any { it.contains(term.value) }
        }
    }
}

fun mergeBookSearchFilter(query: String, key: String, value: String): String {
    if (key.isBlank()) return value.trim()
    val field = fieldForKey(key)
    if (field == SearchField.BASIC || value.isBlank()) {
        val term = "$key:${value.trim()}"
        return listOf(query.trim(), term).filter(String::isNotEmpty).joinToString(" ")
    }

    val terms = parseTerms(query)
    val selectedValue = value.trim().normalizeForSearch()
    val wasSelected = terms.any { it.field == field && it.value == selectedValue }
    val kept = terms.filterNot { it.field == field }.toMutableList()
    if (!wasSelected) {
        kept += SearchTerm(value.trim(), selectedValue, field)
    }
    return kept.joinToString(" ", transform = ::serializeTerm)
}

fun removeBookSearchFilter(query: String, key: String): String {
    val field = fieldForKey(key)
    if (field == SearchField.BASIC) return query.trim()
    return parseTerms(query)
        .filterNot { it.field == field }
        .joinToString(" ", transform = ::serializeTerm)
}

private fun parseTerms(query: String): List<SearchTerm> =
    tokenize(query).mapNotNull { raw ->
        val separator = raw.indexOf(':')
        val hasKey = separator > 0
        val key = if (hasKey) raw.substring(0, separator) else ""
        val value = (if (hasKey) raw.substring(separator + 1) else raw).trim()
        if (value.isEmpty()) return@mapNotNull null
        SearchTerm(value, value.normalizeForSearch(), fieldForKey(key))
    }

private fun tokenize(query: String): List<String> {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var quoted = false
    query.forEach { character ->
        when {
            character == '"' -> quoted = !quoted
            character.isWhitespace() && !quoted -> {
                if (current.isNotEmpty()) {
                    tokens += current.toString()
                    current.clear()
                }
            }
            else -> current.append(character)
        }
    }
    if (current.isNotEmpty()) tokens += current.toString()
    return tokens
}

private fun fieldForKey(key: String): SearchField =
    when (key.lowercase()) {
        "title" -> SearchField.TITLE
        "author" -> SearchField.AUTHOR
        "lang", "language" -> SearchField.LANGUAGE
        "format" -> SearchField.FORMAT
        else -> SearchField.BASIC
    }

private fun serializeTerm(term: SearchTerm): String {
    val key = when (term.field) {
        SearchField.BASIC -> ""
        SearchField.TITLE -> "title:"
        SearchField.AUTHOR -> "author:"
        SearchField.LANGUAGE -> "lang:"
        SearchField.FORMAT -> "format:"
    }
    val raw = if (term.rawValue.contains(' ')) "\"${term.rawValue}\"" else term.rawValue
    return key + raw
}
