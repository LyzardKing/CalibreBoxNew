package com.example.calibreboxnew

import com.example.calibreboxnew.utils.matchesBookSearch
import com.example.calibreboxnew.utils.mergeBookSearchFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookSearchTest {

    @Test
    fun supportsAndCombinedFieldSearchWithQuotedValues() {
        assertTrue(
            matchesBookSearch(
                """author:"Jane Doe" lang:eng format:EPUB hobbit""",
                title = "The Hobbit",
                authors = "Jane Doe",
                description = "A fantasy novel",
                languages = listOf("English", "eng"),
                formats = listOf("EPUB")
            )
        )
        assertFalse(
            matchesBookSearch(
                "format:PDF",
                title = "The Hobbit",
                authors = "Jane Doe",
                description = null,
                languages = emptyList(),
                formats = listOf("EPUB")
            )
        )
    }

    @Test
    fun filterSelectionReplacesOnlyItsOwnFieldAndCanBeToggledOff() {
        val query = mergeBookSearchFilter("hobbit format:EPUB", "author", "Jane Doe")
        assertTrue(query.contains("format:EPUB"))
        assertTrue(query.contains("""author:"Jane Doe""""))
        assertFalse(query.contains("author:Jane"))

        assertTrue(
            mergeBookSearchFilter(query, "author", "Jane Doe")
                .contains("format:EPUB")
        )
        assertFalse(
            mergeBookSearchFilter(query, "author", "Jane Doe")
                .contains("author:")
        )
    }
}
