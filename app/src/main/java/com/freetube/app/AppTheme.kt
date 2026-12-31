package com.freetube.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat

/** Dark, light, or whatever the phone uses. YouTube's pages follow it through the app theme. */
object AppTheme {
    const val DARK = "dark"
    const val LIGHT = "light"
    const val SYSTEM = "system"

    private const val KEY = "theme"
    private fun prefs(context: Context) = context.getSharedPreferences("freetube_theme", Context.MODE_PRIVATE)

    fun current(context: Context): String = prefs(context).getString(KEY, DARK) ?: DARK

    fun set(context: Context, theme: String) {
        prefs(context).edit().putString(KEY, theme).apply()
        apply(context)
    }

    fun apply(context: Context) = AppCompatDelegate.setDefaultNightMode(
        when (current(context)) {
            LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
    )

    fun isDark(config: Configuration): Boolean =
        config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Dark icons on a light status bar and the other way round. */
    fun styleSystemBars(activity: Activity) {
        val light = !isDark(activity.resources.configuration)
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).run {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}
