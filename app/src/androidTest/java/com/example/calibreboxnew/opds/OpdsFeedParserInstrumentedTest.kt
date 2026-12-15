package com.example.calibreboxnew.opds

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class OpdsFeedParserInstrumentedTest {

    @Test
    fun parsesOpds12FeedAndResolvesLinks() {
        val xml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <id>catalog</id>
              <title>OPDS 1.2 Catalog</title>
              <link rel="next" href="next.xml" />
              <entry>
                <id>book-1</id>
                <title>Example Book</title>
                <author><name>Jane Author</name></author>
                <link rel="http://opds-spec.org/acquisition/open-access"
                      href="books/book.epub"
                      type="application/epub+zip" />
              </entry>
              <entry>
                <id>section-1</id>
                <title>Section</title>
                <link rel="subsection" href="section.xml" />
              </entry>
            </feed>
        """.trimIndent()

        val feed = OpdsFeedParser.parse(
            ByteArrayInputStream(xml.toByteArray()),
            "https://example.org/catalog.xml",
            "application/atom+xml"
        )

        assertEquals("OPDS 1.2 Catalog", feed.title)
        assertEquals("https://example.org/next.xml", feed.nextPageUrl)
        val book = feed.entries.first { it.title == "Example Book" }
        assertEquals(listOf("Jane Author"), book.authors)
        assertEquals(
            "https://example.org/books/book.epub",
            book.acquisitions.single().href
        )
        val section = feed.entries.first { it.title == "Section" }
        assertEquals("https://example.org/section.xml", section.detailFeedUrl)
    }

    @Test
    fun parsesOpds20JsonFeed() {
        val json = """
            {
              "metadata": {"title": "OPDS 2.0 Catalog"},
              "links": [
                {"rel": "next", "href": "next.json"},
                {
                  "rel": "search",
                  "href": "https://manybooks.net/opds/search?q={searchTerms}",
                  "templated": true
                }
              ],
              "publications": [
                {
                  "metadata": {
                    "identifier": "book-2",
                    "title": "JSON Book",
                    "author": [{"name": "Alex Author"}]
                  },
                  "links": [
                    {
                      "rel": "http://opds-spec.org/acquisition",
                      "href": "books/json-book.epub",
                      "type": "application/epub+zip"
                    }
                  ]
                }
              ],
              "navigation": [
                {"title": "JSON Section", "href": "section.json", "rel": "subsection"}
              ]
            }
        """.trimIndent()

        val feed = OpdsFeedParser.parse(
            ByteArrayInputStream(json.toByteArray()),
            "https://example.org/catalog.json",
            "application/opds+json"
        )

        assertEquals("OPDS 2.0 Catalog", feed.title)
        assertEquals("https://example.org/next.json", feed.nextPageUrl)
        val searchLink = feed.links.first { it.rel == "search" }
        assertEquals(
            "https://manybooks.net/opds/search?q={searchTerms}",
            searchLink.href
        )
        assertTrue(searchLink.templated)
        val book = feed.entries.first { it.title == "JSON Book" }
        assertEquals(listOf("Alex Author"), book.authors)
        assertEquals(
            "https://example.org/books/json-book.epub",
            book.acquisitions.single().href
        )
        val section = feed.entries.first { it.title == "JSON Section" }
        assertEquals("https://example.org/section.json", section.detailFeedUrl)
    }

    @Test
    fun rejectsUndeclaredXmlPrefix() {
        val xml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Catalog</title>
              <arxiv:comment>Undeclared extension prefix</arxiv:comment>
            </feed>
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) {
            OpdsFeedParser.parse(
                ByteArrayInputStream(xml.toByteArray()),
                "https://example.org/catalog.xml",
                "application/atom+xml"
            )
        }
    }
}
