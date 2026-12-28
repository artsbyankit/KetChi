package app.ketchi.tv

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper

/** Dark, as most rooms are during a movie, or light. The viewer chooses. The player is dark in both. */
object Theme {
    private const val KEY = "dark"

    private fun kept(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun isDark(context: Context) = kept(context).getBoolean(KEY, true)

    fun choose(context: Context, dark: Boolean) = kept(context).edit().putBoolean(KEY, dark).apply()

    /** What Android calls night picks the colours and the sky. */
    fun settings(dark: Boolean) = Configuration().apply {
        uiMode = Configuration.UI_MODE_TYPE_TELEVISION or if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    }

    fun dark(context: Context): Context = ContextThemeWrapper(context, R.style.AppTheme).apply { applyOverrideConfiguration(settings(dark = true)) }
}
