package com.localconnect.speedtest.i18n

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

object LocaleManager {
    private const val PREFS = "app_locale"
    private const val KEY_LANGUAGE_TAG = "language_tag"

    const val SYSTEM = ""
    const val ZH = "zh"
    const val EN = "en"

    val supportedTags = listOf(SYSTEM, ZH, EN)

    fun currentTag(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE_TAG, SYSTEM)
            ?.takeIf { it in supportedTags }
            ?: SYSTEM

    fun setLanguage(context: Context, languageTag: String) {
        val tag = languageTag.takeIf { it in supportedTags } ?: SYSTEM
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE_TAG, tag)
            .apply()
    }

    fun wrap(base: Context): Context {
        val tag = currentTag(base)
        if (tag == SYSTEM) return base

        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}
