package com.example.calibreboxnew.utils

import com.example.calibreboxnew.model.BookFormat
import java.text.NumberFormat
import java.util.Locale

fun calibreLanguageName(code: String): String {
    val displayName = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
    return displayName.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) } ?: code
}

fun calibreLanguages(codes: String?): List<String> =
    codes.orEmpty()
        .split(',')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .flatMap { listOf(it, calibreLanguageName(it)) }
        .distinct()

fun calibreFormats(formatsAndFiles: String?): List<String> =
    formatsAndFiles.orEmpty()
        .split("|||SEP|||")
        .mapNotNull { it.substringBefore(':').takeIf(String::isNotBlank) }
        .distinct()

fun parseBookFormats(formatsAndFiles: String?, formatSizes: String?): List<BookFormat> {
    val sizes = formatSizes.orEmpty()
        .split("|||SEP|||")
        .mapNotNull { entry ->
            val parts = entry.split("|||")
            if (parts.size != 2) return@mapNotNull null
            val size = parts[1].toLongOrNull()
            if (size == null || size <= 0) null else parts[0] to size
        }
        .toMap()
    return formatsAndFiles.orEmpty()
        .split("|||SEP|||")
        .mapNotNull { entry ->
            val parts = entry.split(':', limit = 2)
            if (parts.size != 2 || parts[0].isBlank()) return@mapNotNull null
            val format = parts[0]
            BookFormat(
                format = format,
                fileName = parts[1].substringAfterLast('/'),
                sizeBytes = sizes[format]
            )
        }
        .distinctBy { it.format }
}

fun parseIdentifiers(raw: String?): List<Pair<String, String>> =
    raw.orEmpty()
        .split("|||SEP|||")
        .mapNotNull { entry ->
            val separator = entry.indexOf(':')
            if (separator <= 0 || separator == entry.lastIndex) return@mapNotNull null
            entry.substring(0, separator) to entry.substring(separator + 1)
        }

fun parseTags(raw: String?): List<String> =
    raw.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).distinct()

fun formatFileSize(bytes: Long?): String? {
    if (bytes == null || bytes <= 0) return null
    val kb = 1024.0
    val mb = kb * 1024
    return when {
        bytes < kb -> "$bytes B"
        bytes < mb -> String.format(Locale.getDefault(), "%.1f KB", bytes / kb)
        else -> String.format(Locale.getDefault(), "%.1f MB", bytes / mb)
    }
}

/** Formats Calibre timestamps like "2020-01-02 03:04:05+00:00" into a short date. */
fun formatCalibreDate(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty() || value.startsWith("2000-01-01") || value.startsWith("0100-01-01")) return null
    val normalized = value.replace(' ', 'T')
    return try {
        val date = java.time.OffsetDateTime.parse(normalized).toLocalDate()
        java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .format(date)
    } catch (e: Exception) {
        value.take(10).takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
    }
}

fun formatNumber(value: Double): String = NumberFormat.getNumberInstance().format(value)
