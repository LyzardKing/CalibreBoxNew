package com.example.calibreboxnew.opds

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Locale

data class OpdsBook(
    val id: Long,
    val opdsId: String,
    val title: String,
    val authors: List<String>,
    val description: String?,
    val coverUrl: String?,
    val acquisitions: List<OpdsLink>,
    val metadata: Map<String, List<String>>,
    val detailsUrl: String? = null
)

data class OpdsSyncResult(
    val books: List<OpdsBook>,
    val feedsVisited: Int,
    val errorMessage: String? = null
)

data class OpdsBrowseResult(
    val books: List<OpdsBook>,
    val hasMore: Boolean,
    val localSearchOnly: Boolean,
    val errorMessage: String? = null
)

internal fun expandOpdsSearchTemplate(template: String, query: String): String {
    val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name()).replace("+", "%20")
    val searchNames = setOf("searchTerms", "query", "q", "search")
    val result = StringBuilder()
    var position = 0
    while (position < template.length) {
        val open = template.indexOf('{', position)
        val close = if (open < 0) -1 else template.indexOf('}', open)
        if (close < 0) {
            result.append(template.substring(position))
            break
        }
        result.append(template, position, open)
        val expression = template.substring(open + 1, close)
        position = close + 1

        val operator = expression.firstOrNull()?.takeIf { it == '?' || it == '&' }
        val variables = expression.removePrefix(operator?.toString().orEmpty())
            .split(',')
            .map { variable ->
                var name = variable.trim().trimEnd('?', '*')
                val colon = name.indexOf(':')
                if (colon >= 0) {
                    val suffix = name.substring(colon + 1)
                    name = if (suffix.firstOrNull()?.isDigit() == true) {
                        name.substring(0, colon)
                    } else {
                        suffix
                    }
                }
                name
            }
        val variable = variables.firstOrNull { it.lowercase(Locale.ROOT) in searchNames }
            ?: if (operator != null) variables.firstOrNull().orEmpty() else ""
        if (variable.isEmpty()) continue
        if (operator == null) {
            result.append(encoded)
        } else {
            result.append(if (operator == '?' && !result.contains('?')) '?' else '&')
            result.append(variable).append('=').append(encoded)
        }
    }
    return result.toString()
}

class OpdsCatalogRepository(
    context: Context,
    libraryId: String
) : Closeable {

    private val cache = OpdsCacheDatabase(
        context.applicationContext,
        "opds_catalog_$libraryId.db"
    )

    private var browseUrl: String? = null
    private var rootFeedUrl: String? = null
    private var rootFeed: OpdsFeed? = null
    private var searchTemplate: String? = null
    private var searchDescriptionUrl: String? = null
    private var searchDescriptionTried = false
    private var browseQuery = ""
    private var nextPageUrl: String? = null
    private var localSearchOnly = false
    private val visitedPages = mutableSetOf<String>()
    private val seenBooks = mutableSetOf<String>()

    suspend fun getBooks(): List<OpdsBook> = withContext(Dispatchers.IO) {
        cache.getBooks()
    }

    suspend fun startBrowse(
        rootUrl: String,
        query: String,
        batchSize: Int = DEFAULT_BATCH_SIZE
    ): OpdsBrowseResult = withContext(Dispatchers.IO) {
        resetBrowse()
        browseQuery = query.trim()
        try {
            discoverBrowse(rootUrl)
            val initialUrl = if (browseQuery.isEmpty()) {
                browseUrl.orEmpty()
            } else {
                findSearchUrl(browseQuery) ?: run {
                    localSearchOnly = true
                    browseUrl.orEmpty()
                }
            }
            fetchBrowseBatch(initialUrl, batchSize.coerceAtLeast(1))
        } catch (e: IOException) {
            browseFailure(e, 0)
        } catch (e: XmlPullParserException) {
            browseFailure(IOException("The server returned an invalid OPDS feed: ${e.message}", e), 0)
        } catch (e: IllegalArgumentException) {
            browseFailure(IOException(e.message ?: "Invalid OPDS feed", e), 0)
        }
    }

    suspend fun fetchMore(batchSize: Int = DEFAULT_BATCH_SIZE): OpdsBrowseResult =
        withContext(Dispatchers.IO) {
            val url = nextPageUrl ?: return@withContext OpdsBrowseResult(
                books = emptyList(),
                hasMore = false,
                localSearchOnly = localSearchOnly
            )
            try {
                fetchBrowseBatch(url, batchSize.coerceAtLeast(1))
            } catch (e: IOException) {
                browseFailure(e, visitedPages.size)
            } catch (e: XmlPullParserException) {
                browseFailure(IOException("The server returned an invalid OPDS feed: ${e.message}", e), visitedPages.size)
            } catch (e: IllegalArgumentException) {
                browseFailure(IOException(e.message ?: "Invalid OPDS feed", e), visitedPages.size)
            }
        }

    suspend fun loadDetails(book: OpdsBook): OpdsBook = withContext(Dispatchers.IO) {
        val detailsUrl = book.detailsUrl ?: return@withContext book
        try {
            val feed = downloadFeed(detailsUrl, null).feed
            val acquisitions = feed.entries.flatMap { it.acquisitions }.distinctBy { it.href }
            if (acquisitions.isEmpty()) {
                throw IOException("This book has no downloadable files.")
            }
            val authors = book.authors.ifEmpty { feed.entries.flatMap { it.authors }.distinct() }
            val description = book.description ?: feed.entries.firstNotNullOfOrNull { it.summary }
            val coverUrl = book.coverUrl ?: feed.entries.firstNotNullOfOrNull { it.coverUrl }
            book.copy(
                authors = authors,
                description = description,
                coverUrl = coverUrl,
                acquisitions = acquisitions,
                metadata = feed.entries.flatMap { it.metadata.entries }
                    .groupBy({ it.key }, { it.value })
                    .mapValues { (_, values) -> values.flatten().distinct() },
                detailsUrl = null
            )
        } catch (e: IllegalArgumentException) {
            throw IOException("The server returned invalid book details: ${e.message}", e)
        }
    }

    suspend fun syncAll(rootUrl: String): OpdsSyncResult = withContext(Dispatchers.IO) {
        cache.beginSync()
        val queue = ArrayDeque<String>().apply { add(rootUrl) }
        val visited = mutableSetOf<String>()

        try {
            while (queue.isNotEmpty()) {
                val feedUrl = queue.removeFirst()
                if (!visited.add(feedUrl)) continue

                val previous = cache.getFeed(feedUrl)
                val loaded = downloadFeed(feedUrl, previous)
                if (loaded !== previous) {
                    cache.putFeed(feedUrl, loaded)
                }

                val feed = loaded.feed
                feed.entries.forEach { entry ->
                    entry.toBook()?.let(cache::stageBook)
                    entry.links
                        .asSequence()
                        .filter { it.isSubsection && !it.templated }
                        .forEach { queue.addLast(it.href) }
                }
                feed.nextPageUrl?.let(queue::addLast)
            }

            cache.commitSync()
            OpdsSyncResult(cache.getBooks(), visited.size)
        } catch (e: IOException) {
            cache.abortSync()
            Log.w(TAG, "OPDS sync failed after ${visited.size} feeds", e)
            OpdsSyncResult(
                books = cache.getBooks(),
                feedsVisited = visited.size,
                errorMessage = e.message ?: "Could not sync the OPDS catalog"
            )
        } catch (e: XmlPullParserException) {
            cache.abortSync()
            Log.w(TAG, "Invalid OPDS feed after ${visited.size} feeds", e)
            OpdsSyncResult(
                books = cache.getBooks(),
                feedsVisited = visited.size,
                errorMessage = "The server returned an invalid OPDS feed: ${e.message}"
            )
        } catch (e: IllegalArgumentException) {
            cache.abortSync()
            Log.w(TAG, "Invalid OPDS URL or feed after ${visited.size} feeds", e)
            OpdsSyncResult(
                books = cache.getBooks(),
                feedsVisited = visited.size,
                errorMessage = e.message ?: "The server returned an invalid OPDS feed"
            )
        }
    }

    override fun close() {
        cache.close()
    }

    private fun downloadFeed(url: String, previous: CachedFeed?): CachedFeed {
        val uri = URI(url)
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            throw IOException("OPDS feed links must use http:// or https://")
        }

        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.setRequestProperty(
                "Accept",
                "application/opds+json, application/atom+xml;profile=opds-catalog, " +
                    "application/atom+xml, application/xml, application/json"
            )
            connection.setRequestProperty("User-Agent", USER_AGENT)
            previous?.etag?.let { connection.setRequestProperty("If-None-Match", it) }
            previous?.lastModified?.let {
                connection.setRequestProperty("If-Modified-Since", it)
            }

            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return previous ?: throw IOException(
                    "The OPDS server returned HTTP 304 without a cached feed"
                )
            }
            if (status !in 200..299) {
                throw IOException("OPDS server returned HTTP $status for $url")
            }

            val finalUrl = connection.url.toString()
            val feed = connection.inputStream.use {
                OpdsFeedParser.parse(it, finalUrl, connection.contentType)
            }
            return CachedFeed(
                feed = feed,
                etag = connection.getHeaderField("ETag"),
                lastModified = connection.getHeaderField("Last-Modified")
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun resetBrowse() {
        browseUrl = null
        rootFeedUrl = null
        rootFeed = null
        searchTemplate = null
        searchDescriptionUrl = null
        searchDescriptionTried = false
        browseQuery = ""
        nextPageUrl = null
        localSearchOnly = false
        visitedPages.clear()
        seenBooks.clear()
    }

    private fun discoverBrowse(rootUrl: String) {
        val root = downloadFeed(rootUrl, null).feed
        rootFeed = root
        rootFeedUrl = rootUrl
        val hasBooks = root.entries.any { it.acquisitions.isNotEmpty() }
        browseUrl = if (hasBooks) {
            rootUrl
        } else {
            root.links.firstOrNull(::isNewestLink)?.href
                ?: root.entries.firstNotNullOfOrNull { entry ->
                    entry.links.firstOrNull(::isNewestLink)?.href
                }
                ?: root.entries.firstOrNull {
                it.title.contains("latest", ignoreCase = true) ||
                    it.title.contains("newest", ignoreCase = true)
            }?.detailFeedUrl ?: rootUrl
        }

        val searchLink = root.links.firstOrNull { it.rel.equals("search", ignoreCase = true) }
        if (searchLink != null) {
            if (searchLink.templated || searchLink.href.contains('{')) {
                searchTemplate = searchLink.href
            } else {
                searchDescriptionUrl = searchLink.href
            }
        }
    }

    private fun isNewestLink(link: OpdsLink): Boolean =
        link.rel.equals("newest", ignoreCase = true) ||
            link.rel.equals("http://opds-spec.org/sort/new", ignoreCase = true)

    private fun findSearchUrl(query: String): String? {
        var template = searchTemplate
        if (template == null && !searchDescriptionTried && searchDescriptionUrl != null) {
            searchDescriptionTried = true
            template = loadOpenSearchTemplate(searchDescriptionUrl!!)
            searchTemplate = template
        }
        template ?: return null
        return expandOpdsSearchTemplate(template, query)
    }

    private fun loadOpenSearchTemplate(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (connection.responseCode !in 200..299) {
                throw IOException("OPDS search description returned HTTP ${connection.responseCode}")
            }
            connection.inputStream.use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType != XmlPullParser.START_TAG || parser.name != "Url") continue
                    val type = parser.getAttributeValue(null, "type").orEmpty()
                    val template = parser.getAttributeValue(null, "template").orEmpty()
                    if (type.contains("atom", ignoreCase = true) && template.contains("{searchTerms}")) {
                        val variableStart = template.indexOf('{')
                        return URL(URL(url), template.substring(0, variableStart)).toString() +
                            template.substring(variableStart)
                    }
                }
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchBrowseBatch(startUrl: String, batchSize: Int): OpdsBrowseResult {
        var url = startUrl
        val added = mutableListOf<OpdsBook>()
        var pagesRead = 0

        while (added.size < batchSize && pagesRead < MAX_PAGES_PER_BATCH && url.isNotBlank()) {
            if (!visitedPages.add(url)) {
                nextPageUrl = null
                break
            }
            val feed = if (url == rootFeedUrl && rootFeed != null) {
                rootFeed.also { rootFeed = null }!!
            } else {
                downloadFeed(url, null).feed
            }
            pagesRead++

            for (entry in feed.entries) {
                val book = entry.toBrowseBook(url) ?: continue
                val identity = book.opdsId.ifBlank { book.detailsUrl ?: book.title }
                if (!seenBooks.add(identity)) continue
                added += book.copy(id = cacheId(identity))
                if (added.size >= batchSize) break
            }

            nextPageUrl = feed.nextPageUrl
            if (added.size >= batchSize || nextPageUrl.isNullOrBlank()) break
            url = nextPageUrl!!
        }

        return OpdsBrowseResult(
            books = added,
            hasMore = !nextPageUrl.isNullOrBlank(),
            localSearchOnly = localSearchOnly
        )
    }

    private fun OpdsEntry.toBrowseBook(feedUrl: String): OpdsBook? {
        val directAcquisitions = acquisitions
        if (directAcquisitions.isNotEmpty() && id.isNotBlank()) {
            val extractedAuthors = authors.ifEmpty {
                metadata.filterKeys { it.endsWith("#creator") || it.endsWith("#author") }
                    .values.flatten()
            }
            return OpdsBook(
                id = 0,
                opdsId = id,
                title = title.ifBlank { id },
                authors = extractedAuthors.distinct(),
                description = summary ?: content,
                coverUrl = coverUrl,
                acquisitions = directAcquisitions,
                metadata = metadata
            )
        }
        val detailsUrl = detailFeedUrl ?: return null
        val detailsUri = URI(detailsUrl)
        val detailsHost = detailsUri.host ?: return null
        val feedHost = URI(feedUrl).host ?: return null
        if (!detailsHost.equals(feedHost, ignoreCase = true)) return null
        val path = detailsUri.path.orEmpty()
        if (!GUTENBERG_STUB_PATH.matches(path)) return null
        val bookNumber = GUTENBERG_STUB_PATH.matchEntire(path)?.groupValues?.get(1)
        val gutenbergCover = bookNumber
            ?.takeIf { detailsHost.endsWith("gutenberg.org", ignoreCase = true) }
            ?.let { "https://$detailsHost/cache/epub/$it/pg$it.cover.small.jpg" }
        return OpdsBook(
            id = 0,
            opdsId = id.ifBlank { detailsUrl },
            title = title,
            authors = summary?.lineSequence()?.firstOrNull()?.let(::listOf).orEmpty(),
            description = summary,
            coverUrl = coverUrl ?: gutenbergCover,
            acquisitions = emptyList(),
            metadata = metadata,
            detailsUrl = detailsUrl
        )
    }

    private fun browseFailure(error: IOException, feedsVisited: Int): OpdsBrowseResult {
        Log.w(TAG, "OPDS browse failed after $feedsVisited feeds", error)
        return OpdsBrowseResult(
            books = emptyList(),
            hasMore = false,
            localSearchOnly = localSearchOnly,
            errorMessage = error.message ?: "Could not load the OPDS catalog"
        )
    }

    private fun cacheId(identity: String): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(StandardCharsets.UTF_8))
        return ByteBuffer.wrap(digest, 0, Long.SIZE_BYTES).long and Long.MAX_VALUE
    }

    private fun OpdsEntry.toBook(): StagedOpdsBook? {
        val acquisitions = acquisitions
        if (acquisitions.isEmpty() || id.isBlank()) return null

        val extractedAuthors = authors.ifEmpty {
            metadata
                .filterKeys { it.endsWith("#creator") || it.endsWith("#author") }
                .values
                .flatten()
        }.ifEmpty {
            if (contentType == "text") listOfNotNull(content?.takeIf(String::isNotBlank))
            else emptyList()
        }
        val allMetadata = metadata.toMutableMap()
        if (categories.isNotEmpty()) {
            allMetadata["opds:category"] = categories.mapNotNull { category ->
                category.label ?: category.term
            }
        }

        return StagedOpdsBook(
            opdsId = id,
            title = title.ifBlank { id },
            authors = extractedAuthors.distinct(),
            description = summary ?: content,
            coverUrl = coverUrl,
            acquisitions = acquisitions,
            metadata = allMetadata
        )
    }

    private data class CachedFeed(
        val feed: OpdsFeed,
        val etag: String?,
        val lastModified: String?
    )

    private data class StagedOpdsBook(
        val opdsId: String,
        val title: String,
        val authors: List<String>,
        val description: String?,
        val coverUrl: String?,
        val acquisitions: List<OpdsLink>,
        val metadata: Map<String, List<String>>
    )

    private class OpdsCacheDatabase(
        context: Context,
        name: String
    ) : SQLiteOpenHelper(context, name, null, DATABASE_VERSION) {

        private val json = Json { ignoreUnknownKeys = true }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE feeds (
                    url TEXT PRIMARY KEY NOT NULL,
                    feed_json TEXT NOT NULL,
                    etag TEXT,
                    last_modified TEXT
                )
                """.trimIndent()
            )
            createBookTable(db, BOOKS_TABLE)
            createBookTable(db, STAGING_TABLE, includeLocalId = false)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

        fun getFeed(url: String): CachedFeed? {
            readableDatabase.query(
                FEEDS_TABLE,
                arrayOf("feed_json", "etag", "last_modified"),
                "url = ?",
                arrayOf(url),
                null,
                null,
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                return CachedFeed(
                    feed = json.decodeFromString(cursor.getString(0)),
                    etag = cursor.getStringOrNull(1),
                    lastModified = cursor.getStringOrNull(2)
                )
            }
        }

        fun putFeed(url: String, cached: CachedFeed) {
            val values = ContentValues().apply {
                put("url", url)
                put("feed_json", json.encodeToString(cached.feed.withoutInlineImages()))
                put("etag", cached.etag)
                put("last_modified", cached.lastModified)
            }
            writableDatabase.insertWithOnConflict(
                FEEDS_TABLE,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }

        fun beginSync() {
            writableDatabase.delete(STAGING_TABLE, null, null)
        }

        fun stageBook(book: StagedOpdsBook) {
            val coverUrl = book.coverUrl ?: readableDatabase.query(
                BOOKS_TABLE,
                arrayOf("cover_url"),
                "opds_id = ?",
                arrayOf(book.opdsId),
                null,
                null,
                null
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getStringOrNull(0) else null
            }
            val values = ContentValues().apply {
                put("opds_id", book.opdsId)
                put("title", book.title)
                put("authors_json", json.encodeToString(book.authors))
                put("description", book.description)
                put("cover_url", coverUrl)
                put("acquisitions_json", json.encodeToString(book.acquisitions))
                put("metadata_json", json.encodeToString(book.metadata))
            }
            writableDatabase.insertWithOnConflict(
                STAGING_TABLE,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }

        fun commitSync() {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.query(STAGING_TABLE, null, null, null, null, null, null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val values = ContentValues().apply {
                            put("opds_id", cursor.getString(cursor.getColumnIndexOrThrow("opds_id")))
                            put("title", cursor.getString(cursor.getColumnIndexOrThrow("title")))
                            put("authors_json", cursor.getString(cursor.getColumnIndexOrThrow("authors_json")))
                            put("description", cursor.getStringOrNull(cursor.getColumnIndexOrThrow("description")))
                            put("cover_url", cursor.getStringOrNull(cursor.getColumnIndexOrThrow("cover_url")))
                            put("acquisitions_json", cursor.getString(cursor.getColumnIndexOrThrow("acquisitions_json")))
                            put("metadata_json", cursor.getString(cursor.getColumnIndexOrThrow("metadata_json")))
                        }
                        val opdsId = values.getAsString("opds_id")
                        if (db.update(BOOKS_TABLE, values, "opds_id = ?", arrayOf(opdsId)) == 0) {
                            db.insertOrThrow(BOOKS_TABLE, null, values)
                        }
                    }
                }
                db.delete(
                    BOOKS_TABLE,
                    "opds_id NOT IN (SELECT opds_id FROM $STAGING_TABLE)",
                    null
                )
                db.delete(STAGING_TABLE, null, null)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        fun abortSync() {
            writableDatabase.delete(STAGING_TABLE, null, null)
        }

        fun getBooks(): List<OpdsBook> {
            val books = mutableListOf<OpdsBook>()
            readableDatabase.query(
                BOOKS_TABLE,
                arrayOf(
                    "id",
                    "opds_id",
                    "title",
                    "authors_json",
                    "description",
                    "cover_url",
                    "acquisitions_json",
                    "metadata_json"
                ),
                null,
                null,
                null,
                null,
                "title COLLATE NOCASE"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    books.add(
                        OpdsBook(
                            id = cursor.getLong(0),
                            opdsId = cursor.getString(1),
                            title = cursor.getString(2),
                            authors = json.decodeFromString(cursor.getString(3)),
                            description = cursor.getStringOrNull(4),
                            coverUrl = cursor.getStringOrNull(5),
                            acquisitions = json.decodeFromString(cursor.getString(6)),
                            metadata = json.decodeFromString(cursor.getString(7))
                        )
                    )
                }
            }

            return books
                .groupBy {
                    it.title.trim().lowercase(Locale.ROOT) + "\u0000" +
                        it.authors.joinToString("|") { author -> author.trim().lowercase(Locale.ROOT) }
                }
                .values
                .map { variants ->
                    val first = variants.first()
                    first.copy(
                        acquisitions = variants.flatMap { it.acquisitions }.distinctBy { it.href },
                        coverUrl = variants.firstNotNullOfOrNull { it.coverUrl },
                        metadata = variants
                            .flatMap { it.metadata.entries }
                            .groupBy({ it.key }, { it.value })
                            .mapValues { (_, values) -> values.flatten().distinct() },
                        description = variants.firstNotNullOfOrNull { it.description?.takeIf(String::isNotBlank) }
                    )
                }
        }

        private fun OpdsFeed.withoutInlineImages(): OpdsFeed = copy(
            links = links.filterNot { it.href.startsWith("data:image/", ignoreCase = true) },
            entries = entries.map { entry ->
                entry.copy(
                    links = entry.links.filterNot {
                        it.href.startsWith("data:image/", ignoreCase = true)
                    }
                )
            }
        )

        private fun android.database.Cursor.getStringOrNull(index: Int): String? =
            if (isNull(index)) null else getString(index)

        companion object {
            private const val DATABASE_VERSION = 1
            private const val FEEDS_TABLE = "feeds"
            private const val BOOKS_TABLE = "books"
            private const val STAGING_TABLE = "books_staging"

            private fun createBookTable(
                db: SQLiteDatabase,
                table: String,
                includeLocalId: Boolean = true
            ) {
                val idColumn = if (includeLocalId) "id INTEGER PRIMARY KEY AUTOINCREMENT," else ""
                val opdsIdConstraint = if (includeLocalId) {
                    "TEXT NOT NULL UNIQUE"
                } else {
                    "TEXT PRIMARY KEY NOT NULL"
                }
                db.execSQL(
                    """
                    CREATE TABLE $table (
                        $idColumn
                        opds_id $opdsIdConstraint,
                        title TEXT NOT NULL,
                        authors_json TEXT NOT NULL,
                        description TEXT,
                        cover_url TEXT,
                        acquisitions_json TEXT NOT NULL,
                        metadata_json TEXT NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }
    }

    companion object {
        private const val TAG = "OpdsCatalogRepository"
        private const val CONNECT_TIMEOUT_MILLIS = 15_000
        private const val READ_TIMEOUT_MILLIS = 30_000
        private const val USER_AGENT = "CalibreBoxNew/1.0"
        private const val DEFAULT_BATCH_SIZE = 20
        private const val MAX_PAGES_PER_BATCH = 10
        private val GUTENBERG_STUB_PATH = Regex("^/ebooks/(\\d+)\\.opds$")

    }
}
