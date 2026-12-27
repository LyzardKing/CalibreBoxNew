package com.example.calibreboxnew.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
data object LibraryRoute

@Serializable
data class BookRoute(val libraryId: String, val bookId: Long)

@Serializable
data class OpdsBookRoute(val libraryId: String, val bookId: Long)

@Serializable
data object SettingsRoute

@Serializable
data object LibrariesRoute
