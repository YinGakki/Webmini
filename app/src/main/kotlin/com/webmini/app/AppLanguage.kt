package com.webmini.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * App language preference and locale application. The choice is stored in
 * SharedPreferences and wrapped around every Activity's base context, so it works
 * on all supported Android versions without relying on the system per-app locale.
 */
object AppLanguage {
    const val PREF_LANGUAGE = "language"
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val SIMPLIFIED_CHINESE = "zh-CN"

    val options: List<String> = listOf(SYSTEM, ENGLISH, SIMPLIFIED_CHINESE)

    fun tag(context: Context): String =
        context.appPrefs.getString(PREF_LANGUAGE, SYSTEM)?.takeIf { it in options } ?: SYSTEM

    fun label(context: Context, tag: String): String = when (tag) {
        ENGLISH -> context.getString(R.string.language_english)
        SIMPLIFIED_CHINESE -> context.getString(R.string.language_simplified_chinese)
        else -> context.getString(R.string.language_system)
    }

    /** Returns a context configured for the saved language, or [base] when following the system. */
    fun wrap(base: Context): Context {
        val tag = tag(base)
        if (tag == SYSTEM) return base
        val locale = when (tag) {
            ENGLISH -> Locale.ENGLISH
            SIMPLIFIED_CHINESE -> Locale.SIMPLIFIED_CHINESE
            else -> return base
        }
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
