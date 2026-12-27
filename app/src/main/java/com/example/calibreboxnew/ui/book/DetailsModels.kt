package com.example.calibreboxnew.ui.book

import com.example.calibreboxnew.data.download.DownloadState

sealed interface BookDetailsEvent {
    data class Open(val uri: String, val mimeType: String) : BookDetailsEvent
    data class Share(val uri: String, val mimeType: String, val title: String) : BookDetailsEvent
    data class Message(val text: String) : BookDetailsEvent
}

data class DetailsFormatUi(
    val key: String,
    val label: String,
    val detail: String?,
    val downloadState: DownloadState?,
    val isDownloaded: Boolean,
    val canOpenWith: Boolean = true,
    val canShare: Boolean = true,
    val canSendToKobo: Boolean = true
)
