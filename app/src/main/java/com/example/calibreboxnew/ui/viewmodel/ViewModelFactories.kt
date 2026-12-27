package com.example.calibreboxnew.ui.viewmodel

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.calibreboxnew.CalibreBoxApp

object ViewModelFactories {

    fun app(app: CalibreBoxApp): ViewModelProvider.Factory = viewModelFactory {
        initializer { AppViewModel(app) }
    }

    fun library(app: CalibreBoxApp): ViewModelProvider.Factory = viewModelFactory {
        initializer { LibraryViewModel(app.container) }
    }

    fun libraries(app: CalibreBoxApp): ViewModelProvider.Factory = viewModelFactory {
        initializer { LibrariesViewModel(app.container) }
    }

    fun settings(app: CalibreBoxApp): ViewModelProvider.Factory = viewModelFactory {
        initializer { SettingsViewModel(app.container) }
    }

    fun bookDetails(
        app: CalibreBoxApp,
        libraryId: String,
        bookId: Long
    ): ViewModelProvider.Factory = viewModelFactory {
        initializer { BookDetailsViewModel(app.container, libraryId, bookId) }
    }

    fun opdsBookDetails(
        app: CalibreBoxApp,
        libraryId: String,
        bookId: Long
    ): ViewModelProvider.Factory = viewModelFactory {
        initializer { OpdsBookDetailsViewModel(app.container, libraryId, bookId) }
    }
}
