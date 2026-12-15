package com.example.calibreboxnew.opds

import kotlinx.serialization.Serializable
import org.readium.r2.opds.OPDS1Parser
import org.readium.r2.opds.OPDS2Parser
import org.readium.r2.shared.opds.Feed as ReadiumFeed
import org.readium.r2.shared.publication.Link as ReadiumLink
import org.readium.r2.shared.publication.Publication as ReadiumPublication
import org.readium.r2.shared.util.Url as ReadiumUrl
import java.io.InputStream

@Serializable
data class OpdsLink(
    val href: String,
    val rel: String,
    val type: String? = null,
    val title: String? = null,
    val length: String? = null,
    val templated: Boolean = false
) {
    val isAcquisition: Boolean
        get() = rel.startsWith(ACQUISITION_RELATION, ignoreCase = true)

    val isSubsection: Boolean
        get() = rel.equals("subsection", ignoreCase = true)

    companion object {
        private const val ACQUISITION_RELATION = "http://opds-spec.org/acquisition"
    }
}

@Serializable
data class OpdsCategory(
    val term: String?,
    val scheme: String?,
    val label: String?
)

@Serializable
data class OpdsEntry(
    val id: String,
    val title: String,
    val authors: List<String>,
    val content: String?,
    val contentType: String?,
    val summary: String?,
    val updated: String?,
    val published: String?,
    val categories: List<OpdsCategory>,
    val links: List<OpdsLink>,
    val metadata: Map<String, List<String>>
) {
    val acquisitions: List<OpdsLink>
        get() = links.filter { it.isAcquisition && !it.templated }

    val coverUrl: String?
        get() = links.firstOrNull {
            it.rel.equals("http://opds-spec.org/image", ignoreCase = true) ||
                it.rel.equals("cover", ignoreCase = true)
        }?.href ?: links.firstOrNull {
            it.rel.equals("http://opds-spec.org/image/thumbnail", ignoreCase = true) ||
                it.rel.equals("http://opds-spec.org/image-thumbnail", ignoreCase = true)
        }?.href

    val detailFeedUrl: String?
        get() = links.firstOrNull { it.isSubsection && !it.templated }?.href
}

@Serializable
data class OpdsFeed(
    val id: String,
    val title: String,
    val updated: String?,
    val links: List<OpdsLink>,
    val entries: List<OpdsEntry>
) {
    val nextPageUrl: String?
        get() = links.firstOrNull {
            it.rel.equals("next", ignoreCase = true) && !it.templated
        }?.href
}

object OpdsFeedParser {

    fun parse(
        input: InputStream,
        sourceUrl: String,
        contentType: String? = null
    ): OpdsFeed {
        val source = ReadiumUrl(sourceUrl)
            ?: throw IllegalArgumentException("The OPDS feed URL is invalid")
        val data = input.readBytes()
        val parsed = try {
            if (isJsonFeed(contentType, data)) {
                OPDS2Parser.parse(data, source)
            } else {
                OPDS1Parser.parse(data, source)
            }
        } catch (e: Exception) {
            throw IllegalArgumentException(
                "The server returned an invalid OPDS feed: ${e.message}",
                e
            )
        }
        val feed = parsed.feed
            ?: throw IllegalArgumentException("The response did not contain an OPDS feed")
        return feed.toOpdsFeed(source)
    }

    private fun isJsonFeed(contentType: String?, data: ByteArray): Boolean {
        if (contentType?.contains("json", ignoreCase = true) == true) return true
        val firstNonWhitespace = data.firstOrNull {
            it != ' '.code.toByte() &&
                it != '\n'.code.toByte() &&
                it != '\r'.code.toByte() &&
                it != '\t'.code.toByte()
        }
        return firstNonWhitespace == '{'.code.toByte()
    }

    private fun ReadiumFeed.toOpdsFeed(baseUrl: ReadiumUrl): OpdsFeed {
        val entries = buildList {
            publications.forEach { add(it.toOpdsEntry(baseUrl)) }
            groups.forEach { group ->
                group.publications.forEach { add(it.toOpdsEntry(baseUrl)) }
                group.navigation.forEach { add(it.toNavigationEntry(baseUrl)) }
            }
            navigation.forEach { add(it.toNavigationEntry(baseUrl)) }
        }
        return OpdsFeed(
            id = href.toString(),
            title = title,
            updated = metadata.modified?.toString(),
            links = links.flatMap { it.toOpdsLinks(baseUrl) },
            entries = entries
        )
    }

    private fun ReadiumPublication.toOpdsEntry(baseUrl: ReadiumUrl): OpdsEntry {
        val publicationMetadata = metadata
        val authors = publicationMetadata.authors.map { it.name }
        val categories = publicationMetadata.subjects.map { subject ->
            OpdsCategory(
                term = subject.code,
                scheme = subject.scheme,
                label = subject.name
            )
        }
        val imageLinks = subcollections["images"].orEmpty().flatMap { it.links }
        val opdsLinks = (links + imageLinks).flatMap { it.toOpdsLinks(baseUrl) }
        val entryMetadata = publicationMetadata.otherMetadata
            .mapValues { (_, value) -> value.toMetadataValues() }
            .toMutableMap()
        publicationMetadata.identifier?.let { entryMetadata["id"] = listOf(it) }
        publicationMetadata.localizedTitle?.string?.let {
            entryMetadata["title"] = listOf(it)
        }
        publicationMetadata.modified?.let {
            entryMetadata["updated"] = listOf(it.toString())
        }
        publicationMetadata.published?.let {
            entryMetadata["published"] = listOf(it.toString())
        }
        if (authors.isNotEmpty()) {
            entryMetadata["http://purl.org/dc/elements/1.1/#creator"] = authors
        }
        if (publicationMetadata.languages.isNotEmpty()) {
            entryMetadata["http://purl.org/dc/terms/#language"] = publicationMetadata.languages
        }
        val publishers = publicationMetadata.publishers.map { it.name }
        if (publishers.isNotEmpty()) {
            entryMetadata["http://purl.org/dc/terms/#publisher"] = publishers
        }

        return OpdsEntry(
            id = publicationMetadata.identifier.orEmpty(),
            title = publicationMetadata.localizedTitle?.string.orEmpty(),
            authors = authors,
            content = null,
            contentType = null,
            summary = publicationMetadata.description,
            updated = publicationMetadata.modified?.toString(),
            published = publicationMetadata.published?.toString(),
            categories = categories,
            links = opdsLinks,
            metadata = entryMetadata
        )
    }

    private fun ReadiumLink.toNavigationEntry(baseUrl: ReadiumUrl): OpdsEntry {
        val opdsLinks = toOpdsLinks(baseUrl)
        val href = opdsLinks.firstOrNull()?.href.orEmpty()
        return OpdsEntry(
            id = href,
            title = title ?: href,
            authors = emptyList(),
            content = null,
            contentType = null,
            summary = null,
            updated = null,
            published = null,
            categories = emptyList(),
            links = opdsLinks,
            metadata = emptyMap()
        )
    }

    private fun ReadiumLink.toOpdsLinks(baseUrl: ReadiumUrl): List<OpdsLink> {
        val isTemplated = href.isTemplated
        val resolvedHref = if (isTemplated) href.toString() else href.resolve(baseUrl).toString()
        return (rels.ifEmpty { setOf("alternate") }).map { relation ->
            OpdsLink(
                href = resolvedHref,
                rel = relation,
                type = mediaType?.toString(),
                title = title,
                templated = isTemplated
            )
        }
    }

    private fun Any.toMetadataValues(): List<String> = when (this) {
        is Iterable<*> -> mapNotNull { it?.toString() }
        else -> listOf(toString())
    }
}
