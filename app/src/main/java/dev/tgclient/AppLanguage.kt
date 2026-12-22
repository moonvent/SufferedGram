package dev.tgclient

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

private val defaultAppLocales = LocaleList(Locale.ENGLISH)

internal fun appLanguageConfiguration(): Configuration = Configuration().apply {
    setLocales(defaultAppLocales)
}

internal fun Context.withAppLanguage(): Context = createConfigurationContext(appLanguageConfiguration())
