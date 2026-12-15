package com.example.calibreboxnew.ui.settings

import android.content.Context
import androidx.core.content.edit

enum class ThemeMode(val label: String) {
    SYSTEM("System default"),
    LIGHT("Light"),
    DARK("Dark")
}

object ThemeSettings {
    private const val PREFERENCES_NAME = "app_settings"
    private const val THEME_MODE_KEY = "theme_mode"

    fun getMode(context: Context): ThemeMode {
        val name = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(THEME_MODE_KEY, null)
        return ThemeMode.entries.firstOrNull { it.name == name } ?: ThemeMode.SYSTEM
    }

    fun setMode(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit {
                putString(THEME_MODE_KEY, mode.name)
            }
    }
}
