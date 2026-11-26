package com.meditag

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Idioma de la app (como en LeeTuAgenda y sphera): «Idioma del móvil», Español, English o Euskara.
 * - Android 13+: se usa el idioma por app del sistema (también se puede cambiar en
 *   Ajustes → Aplicaciones → MediTag → Idioma).
 * - Android 8–12: se guarda en las preferencias y se aplica a cada pantalla y notificación.
 */
object Lang {
    /** Código de idioma ("" = idioma del móvil) y texto que se muestra en el selector. */
    val OPTIONS = listOf("" to R.string.lang_system, "es" to R.string.lang_es, "en" to R.string.lang_en, "eu" to R.string.lang_eu)

    private const val KEY = "language"

    private fun sp(ctx: Context) = (ctx.applicationContext ?: ctx).getSharedPreferences("meditag", Context.MODE_PRIVATE)

    fun current(ctx: Context): String =
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.getSystemService(LocaleManager::class.java).applicationLocales.let {
                if (it.isEmpty) "" else it[0].language
            }
        } else sp(ctx).getString(KEY, "") ?: ""

    fun set(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            // El sistema guarda la elección y vuelve a crear las pantallas en el nuevo idioma
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            sp(activity).edit().putString(KEY, tag).apply()
            activity.recreate()
        }
    }

    /** Contexto con el idioma elegido (en Android 13+ el sistema ya lo aplica solo). */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = sp(base).getString(KEY, "") ?: ""
        if (tag.isEmpty()) return base
        val loc = Locale.forLanguageTag(tag)
        Locale.setDefault(loc) // fechas y nombres de días/meses en el idioma elegido
        val conf = Configuration(base.resources.configuration)
        conf.setLocale(loc)
        return base.createConfigurationContext(conf)
    }

    /** Idioma con el que se están mostrando los textos (para formatear fechas). */
    fun locale(ctx: Context): Locale = ctx.resources.configuration.locales[0]
}
