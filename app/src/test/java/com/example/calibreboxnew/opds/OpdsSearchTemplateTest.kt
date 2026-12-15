package com.example.calibreboxnew.opds

import org.junit.Assert.assertEquals
import org.junit.Test

class OpdsSearchTemplateTest {

    @Test
    fun encodesSearchTermsAndExpandsOptionalCaseInsensitivePlaceholder() {
        assertEquals(
            "https://example.org/search?q=Jane%20Doe",
            expandOpdsSearchTemplate(
                "https://example.org/search?q={searchTerms?}",
                "Jane Doe"
            )
        )
        assertEquals(
            "https://example.org/search?q=C%2B%2B",
            expandOpdsSearchTemplate(
                "https://example.org/search?q={SEARCHTERMS}",
                "C++"
            )
        )
        assertEquals(
            "https://example.org/search?query=Jane%20Doe",
            expandOpdsSearchTemplate(
                "https://example.org/search{?query,sort}",
                "Jane Doe"
            )
        )
    }
}
