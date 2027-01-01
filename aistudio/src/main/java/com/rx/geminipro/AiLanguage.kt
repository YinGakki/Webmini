package com.rx.geminipro

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Applies Webmini's saved app-language preference to the AI Studio activity. */
object AiLanguage {
    private const val PREFS = "webmini_prefs"
    private const val KEY = "language"

    fun wrap(base: Context): Context {
        val tag = base.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "system") ?: "system"
        val locale = when (tag) {
            "en" -> Locale.ENGLISH
            "zh-CN" -> Locale.SIMPLIFIED_CHINESE
            else -> return base
        }
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
