package com.example.calibreboxnew.opds

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

@Serializable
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

data class OpdsBrowseResult(
    val books: List<OpdsBook>,
    val hasMore: Boolean,
    val localSearchOnly: Boolean,
    val errorMessage: String? = null,
    val fromCache: Boolean = false
)

internal fun expandOpdsSearchTemplate(template: String, query: String): String {
    val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name()).replace("+", "%20")
    val searchNames = setOf("searchterms", "query", "q", "search")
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

/**
 * Offline-capable OPDS catalog client. Feed pages are cached with ETag/Last-Modified
 * revalidation; browsed books and loaded details are persisted so the grid and details
 * screens work without a connection. Public methods are serialized because browse state
 * (pagination, visited pages) is per instance.
 */
class OpdsCatalogRepository(
    context: Context,
    libraryId: String
) : Closeable {

    private val cache = OpdsCacheDatabase(
        context.applicationContext,
        "opds_catalog_$libraryId.db"
    )
    private val mutex = Mutex()

    private var browseUrl: String? = null
    private var rootFeedUrl: String? = null
    private var rootFeed: OpdsFeed? = null
    private var searchTemplate: String? = null
    private var searchDescriptionUrl: String? = null
    private var searchDescriptionTried = false
    private var browseQuery = ""
    private var browseCacheKey = ""
    private var nextPageUrl: String? = null
    private var localSearchOnly = false
    private val visitedPages = mutableSetOf<String>()
    private val seenBooks = mutableSetOf<String>()
    private val accumulatedBooks = mutableListOf<OpdsBook>()

    suspend fun startBrowse(
        rootUrl: String,
        query: String,
        batchSize: Int = DEFAULT_BATCH_SIZE
    ): OpdsBrowseResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            resetBrowse()
            browseQuery = query.trim()
            browseCacheKey = cacheKey(rootUrl, browseQuery)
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
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "OPDS browse failed for $rootUrl", e)
                val message = friendlyError(e)
                val cached = cachedBrowseResult(browseCacheKey)
                cached?.copy(errorMessage = message, fromCache = true)
                    ?: OpdsBrowseResult(
                        books = emptyList(),
                        hasMore = false,
                        localSearchOnly = localSearchOnly,
                        errorMessage = message
                    )
            }
        }
    }

    suspend fun fetchMore(batchSize: Int = DEFAULT_BATCH_SIZE): OpdsBrowseResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val url = nextPageUrl ?: return@withContext OpdsBrowseResult(
                books = emptyList(),
                hasMore = false,
                localSearchOnly = localSearchOnly
            )
            try {
                fetchBrowseBatch(url, batchSize.coerceAtLeast(1))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "OPDS load more failed", e)
                OpdsBrowseResult(
                    books = emptyList(),
                    hasMore = nextPageUrl != null,
                    localSearchOnly = localSearchOnly,
                    errorMessage = friendlyError(e)
                )
            }
        }
    }

    suspend fun cachedBrowse(rootUrl: String, query: String): OpdsBrowseResult? =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                cachedBrowseResult(cacheKey(rootUrl, query.trim()))?.copy(fromCache = true)
            }
        }

    suspend fun loadDetails(book: OpdsBook): OpdsBook = mutex.withLock {
        withContext(Dispatchers.IO) {
            val base = book
            val detailsUrl = base.detailsUrl ?: return@withContext base
            try {
                val feed = downloadFeed(detailsUrl, cache.getFeed(detailsUrl)).feed
                val acquisitions = feed.entries.flatMap { it.acquisitions }.distinctBy { it.href }
                if (acquisitions.isEmpty()) {
                    throw IOException("This book has no downloadable files.")
                }
                val authors = base.authors.ifEmpty { feed.entries.flatMap { it.authors }.distinct() }
                val description = base.description ?: feed.entries.firstNotNullOfOrNull { it.summary }
                val coverUrl = base.coverUrl ?: feed.entries.firstNotNullOfOrNull { it.coverUrl }
                val merged = base.copy(
                    authors = authors,
                    description = description,
                    coverUrl = coverUrl,
                    acquisitions = acquisitions,
                    metadata = feed.entries.flatMap { it.metadata.entries }
                        .groupBy({ it.key }, { it.value })
                        .mapValues { (_, values) -> values.flatten().distinct() },
                    detailsUrl = null
                )
                cache.putBook(merged)
                merged
            } catch (e: IllegalArgumentException) {
                throw IOException("The server returned invalid book details: ${e.message}", e)
            }
        }
    }

    suspend fun getCachedBook(bookId: Long): OpdsBook? = mutex.withLock {
        withContext(Dispatchers.IO) { cache.getBook(bookId) }
    }

    override fun close() {
        cache.close()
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
        accumulatedBooks.clear()
    }

    private fun discoverBrowse(rootUrl: String) {
        val root = downloadFeed(rootUrl, cache.getFeed(rootUrl)).feed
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

        while (pagesRead < MAX_PAGES_PER_BATCH && url.isNotBlank() && added.size < batchSize) {
            if (!visitedPages.add(url)) {
                nextPageUrl = null
                break
            }
            val feed = if (url == rootFeedUrl && rootFeed != null) {
                rootFeed.also { rootFeed = null }!!
            } else {
                downloadFeed(url, cache.getFeed(url)).feed
            }
            pagesRead++

            for (entry in feed.entries) {
                val book = entry.toBrowseBook(url) ?: continue
                val identity = book.opdsId.ifBlank { book.detailsUrl ?: book.title }
                if (!seenBooks.add(identity)) continue
                val withId = book.copy(id = cacheId(identity))
                added += withId
                accumulatedBooks += withId
            }

            nextPageUrl = feed.nextPageUrl
            if (nextPageUrl.isNullOrBlank()) break
            url = nextPageUrl!!
        }

        cache.putBooks(accumulatedBooks)
        val hasMore = !nextPageUrl.isNullOrBlank()
        cache.putBrowse(
            browseCacheKey,
            BrowseCache(
                bookIds = accumulatedBooks.map { it.id },
                hasMore = hasMore,
                localSearchOnly = localSearchOnly,
                savedAt = System.currentTimeMillis()
            )
        )
        return OpdsBrowseResult(
            books = added,
            hasMore = hasMore,
            localSearchOnly = localSearchOnly
        )
    }

    private fun cachedBrowseResult(key: String): OpdsBrowseResult? {
        val cached = cache.getBrowse(key) ?: return null
        val booksById = cache.getBooksByIds(cached.bookIds).associateBy { it.id }
        val books = cached.bookIds.mapNotNull { booksById[it] }
        if (books.isEmpty()) return null
        return OpdsBrowseResult(
            books = books,
            hasMore = cached.hasMore,
            localSearchOnly = cached.localSearchOnly
        )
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
            val cached = CachedFeed(
                feed = feed,
                etag = connection.getHeaderField("ETag"),
                lastModified = connection.getHeaderField("Last-Modified")
            )
            cache.putFeed(url, cached)
            return cached
        } finally {
            connection.disconnect()
        }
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

    private fun cacheId(identity: String): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(StandardCharsets.UTF_8))
        return ByteBuffer.wrap(digest, 0, Long.SIZE_BYTES).long and Long.MAX_VALUE
    }

    private fun cacheKey(rootUrl: String, query: String): String =
        rootUrl.trim() + "\n" + query.trim()

    private fun friendlyError(error: Throwable): String = when (error) {
        is XmlPullParserException -> "The server returned an invalid OPDS feed."
        is IOException -> error.message?.takeIf(String::isNotBlank) ?: "Could not reach the OPDS catalog."
        else -> error.message?.takeIf(String::isNotBlank) ?: "Could not load the OPDS catalog."
    }

    private data class CachedFeed(
        val feed: OpdsFeed,
        val etag: String?,
        val lastModified: String?
    )

    private data class BrowseCache(
        val bookIds: List<Long>,
        val hasMore: Boolean,
        val localSearchOnly: Boolean,
        val savedAt: Long
    )

    private class OpdsCacheDatabase(
        context: Context,
        name: String
    ) : SQLiteOpenHelper(context, name, null, DATABASE_VERSION) {

        private val json = Json { ignoreUnknownKeys = true }

        override fun onCreate(db: SQLiteDatabase) {
            createCommonTables(db)
            createBookCacheTables(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                createBookCacheTables(db)
            }
        }

        private fun createCommonTables(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS feeds (
                    url TEXT PRIMARY KEY NOT NULL,
                    feed_json TEXT NOT NULL,
                    etag TEXT,
                    last_modified TEXT
                )
                """.trimIndent()
            )
        }

        private fun createBookCacheTables(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS cached_books (
                    id INTEGER PRIMARY KEY NOT NULL,
                    book_json TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS cached_browses (
                    cache_key TEXT PRIMARY KEY NOT NULL,
                    book_ids_json TEXT NOT NULL,
                    has_more INTEGER NOT NULL,
                    local_search_only INTEGER NOT NULL,
                    saved_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }

        fun getFeed(url: String): CachedFeed? {
            readableDatabase.query(
                "feeds",
                arrayOf("feed_json", "etag", "last_modified"),
                "url = ?",
                arrayOf(url),
                null,
                null,
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                return try {
                    CachedFeed(
                        feed = json.decodeFromString(cursor.getString(0)),
                        etag = cursor.getStringOrNull(1),
                        lastModified = cursor.getStringOrNull(2)
                    )
                } catch (e: Exception) {
                    null
                }
            }
        }

        fun putFeed(url: String, cached: CachedFeed) {
            val imageFreeFeed = cached.feed.withoutInlineImages()
            val values = ContentValues().apply {
                put("url", url)
                put("feed_json", json.encodeToString(imageFreeFeed))
                put("etag", cached.etag)
                put("last_modified", cached.lastModified)
            }
            writableDatabase.insertWithOnConflict(
                "feeds",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }

        fun putBooks(books: List<OpdsBook>) {
            if (books.isEmpty()) return
            val db = writableDatabase
            db.beginTransaction()
            try {
                books.forEach { book ->
                    db.insertWithOnConflict(
                        "cached_books",
                        null,
                        ContentValues().apply {
                            put("id", book.id)
                            put("book_json", json.encodeToString(book))
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        fun putBook(book: OpdsBook) {
            writableDatabase.insertWithOnConflict(
                "cached_books",
                null,
                ContentValues().apply {
                    put("id", book.id)
                    put("book_json", json.encodeToString(book))
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }

        fun getBook(bookId: Long): OpdsBook? {
            readableDatabase.query(
                "cached_books",
                arrayOf("book_json"),
                "id = ?",
                arrayOf(bookId.toString()),
                null,
                null,
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                return try {
                    json.decodeFromString<OpdsBook>(cursor.getString(0))
                } catch (e: Exception) {
                    null
                }
            }
        }

        fun getBooksByIds(ids: List<Long>): List<OpdsBook> =
            ids.chunked(500).flatMap { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                readableDatabase.query(
                    "cached_books",
                    arrayOf("id", "book_json"),
                    "id IN ($placeholders)",
                    chunk.map { it.toString() }.toTypedArray(),
                    null,
                    null,
                    null
                ).use { cursor ->
                    val result = mutableListOf<OpdsBook>()
                    while (cursor.moveToNext()) {
                        runCatching { json.decodeFromString<OpdsBook>(cursor.getString(1)) }
                            .getOrNull()?.let { result += it }
                    }
                    result
                }
            }

        fun putBrowse(key: String, browse: BrowseCache) {
            val values = ContentValues().apply {
                put("cache_key", key)
                put("book_ids_json", json.encodeToString(browse.bookIds))
                put("has_more", if (browse.hasMore) 1 else 0)
                put("local_search_only", if (browse.localSearchOnly) 1 else 0)
                put("saved_at", browse.savedAt)
            }
            writableDatabase.insertWithOnConflict(
                "cached_browses",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }

        fun getBrowse(key: String): BrowseCache? {
            readableDatabase.query(
                "cached_browses",
                arrayOf("book_ids_json", "has_more", "local_search_only", "saved_at"),
                "cache_key = ?",
                arrayOf(key),
                null,
                null,
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                return try {
                    BrowseCache(
                        bookIds = json.decodeFromString(cursor.getString(0)),
                        hasMore = cursor.getInt(1) != 0,
                        localSearchOnly = cursor.getInt(2) != 0,
                        savedAt = cursor.getLong(3)
                    )
                } catch (e: Exception) {
                    null
                }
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

        private fun Cursor.getStringOrNull(index: Int): String? =
            if (isNull(index)) null else getString(index)

        companion object {
            private const val DATABASE_VERSION = 2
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
