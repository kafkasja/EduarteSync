package dev.eduartesync.settings

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import dev.eduartesync.R
import dev.eduartesync.sync.Notifier
import dev.eduartesync.widget.LessonWidget
import java.util.Locale

enum class AppLanguage(val tag: String, @StringRes val labelRes: Int) {
    SYSTEM("", R.string.language_system),
    ENGLISH("en", R.string.language_english),
    DUTCH("nl", R.string.language_dutch);

    companion object {
        fun fromTag(tag: String?): AppLanguage = when (tag?.lowercase()?.substringBefore('-')) {
            "en" -> ENGLISH
            "nl" -> DUTCH
            else -> SYSTEM
        }
    }
}

/**
 * Per-app language helper (English / Dutch / Follow system). Uses AppCompat's per-app locale API
 * for activities (and Android 13+ system integration), plus [localize] so notifications, widgets,
 * and plain Activities stay in the chosen language on Android 8-12 too.
 */
object AppLocale {
    fun current(context: Context): AppLanguage {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (!locales.isEmpty) {
            return AppLanguage.fromTag(locales[0]?.language)
        }
        return if (Build.VERSION.SDK_INT >= 33) AppLanguage.SYSTEM else AppSettings(context).language
    }

    fun apply(context: Context, language: AppLanguage) {
        AppSettings(context).language = language
        val locales = if (language == AppLanguage.SYSTEM) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language.tag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
        val localized = localize(context.applicationContext)
        Notifier.ensureChannels(localized)
        LessonWidget.refresh(localized)
    }

    /** Wraps [context] with the user's chosen language when needed (background workers, widgets, API < 33). */
    fun localize(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val lang = current(context)
        if (lang == AppLanguage.SYSTEM) return context
        val target = Locale.forLanguageTag(lang.tag)
        val currentLocale = context.resources.configuration.locales[0]
        if (currentLocale?.language == target.language) return context
        val config = Configuration(context.resources.configuration)
        config.setLocale(target)
        return context.createConfigurationContext(config)
    }

    /** Locale for formatting weekdays, months and numbers in the active app language. */
    fun displayLocale(context: Context): Locale {
        val locale = context.resources.configuration.locales[0]
        return if (locale?.language.equals("nl", ignoreCase = true)) {
            Locale.forLanguageTag("nl")
        } else {
            Locale.ENGLISH
        }
    }
}
