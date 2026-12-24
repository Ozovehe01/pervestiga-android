package app.pervestiga.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.pervestiga.R

/**
 * The app's type (SIL Open Font License), one file for each weight: some phones (Xiaomi's) swap a variable font
 * set to a weight for the phone's own.
 */
internal object Fonts {
    val display = FontFamily(Font(R.font.archivo_mighty, FontWeight(780)))
    val sans = FontFamily(Font(R.font.archivo_regular, FontWeight.Normal), Font(R.font.archivo_medium, FontWeight.Medium), Font(R.font.archivo_semibold, FontWeight.SemiBold))
    val mono = FontFamily(Font(R.font.jetbrains_mono_regular, FontWeight.Normal), Font(R.font.jetbrains_mono_medium, FontWeight.Medium), Font(R.font.jetbrains_mono_bold, FontWeight.Bold))
}

/** The app's own letters for what is drawn straight on a canvas (charts, the map). */
object Letters {
    private var plain: android.graphics.Typeface? = null
    private var bold: android.graphics.Typeface? = null
    fun load(context: Context) {
        fun face(id: Int) = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, id) }.getOrNull()
        plain = face(R.font.archivo_regular)
        bold = face(R.font.archivo_semibold)
    }

    fun on(paint: android.graphics.Paint, strong: Boolean = false) {
        paint.typeface = if (strong) bold ?: android.graphics.Typeface.DEFAULT_BOLD else plain ?: android.graphics.Typeface.DEFAULT
    }
}

/** The theme the user chose, kept on the phone. */
object ThemePref {
    private const val KEY = "theme"
    val current = mutableStateOf(ThemeChoice.System)
    fun load(context: Context) {
        val v = context.getSharedPreferences("pervestiga", Context.MODE_PRIVATE).getString(KEY, null)
        current.value = ThemeChoice.entries.firstOrNull { it.name == v } ?: ThemeChoice.System
    }
    fun set(context: Context, choice: ThemeChoice) {
        context.getSharedPreferences("pervestiga", Context.MODE_PRIVATE).edit().putString(KEY, choice.name).apply()
        current.value = choice
    }
}

@Composable
fun isDark(): Boolean = when (ThemePref.current.value) {
    ThemeChoice.System -> isSystemInDarkTheme()
    ThemeChoice.Light -> false
    ThemeChoice.Dark -> true
}
