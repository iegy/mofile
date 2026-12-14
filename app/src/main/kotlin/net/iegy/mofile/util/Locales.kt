package net.iegy.mofile.util

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import net.iegy.mofile.data.AppLanguage
import java.util.Locale

/** App language: the system per-app setting on Android 13+, a wrapped context before that. */
object Locales {
    fun wrap(base: Context, lang: AppLanguage): Context {
        if (Build.VERSION.SDK_INT >= 33 || lang == AppLanguage.SYSTEM) return base
        val locale = Locale.forLanguageTag(lang.tag)
        Locale.setDefault(locale)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(locale)
        cfg.setLayoutDirection(locale)
        return base.createConfigurationContext(cfg)
    }

    fun apply(activity: Activity, lang: AppLanguage) {
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (lang == AppLanguage.SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(lang.tag)
        } else {
            activity.recreate()
        }
    }
}
