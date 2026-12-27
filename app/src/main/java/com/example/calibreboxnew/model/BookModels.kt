package com.example.calibreboxnew.model

data class BookListItem(
    val id: Long,
    val title: String,
    val path: String,
    val hasCover: Boolean,
    val description: String?,
    val authors: List<String>,
    val languages: List<String>,
    val formats: List<String>
)

data class BookFormat(
    val format: String,
    val fileName: String,
    val sizeBytes: Long?
)

data class BookDetails(
    val id: Long,
    val title: String,
    val authors: List<String>,
    val descriptionHtml: String?,
    val path: String,
    val hasCover: Boolean,
    val formats: List<BookFormat>,
    val languages: List<String>,
    val series: String?,
    val seriesIndex: Double?,
    val publisher: String?,
    val tags: List<String>,
    val published: String?,
    val added: String?,
    val rating: Int?,
    val identifiers: List<Pair<String, String>>,
    val isbn: String?
)
