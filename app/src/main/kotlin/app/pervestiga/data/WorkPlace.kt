package app.pervestiga.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where the Assistant and the terminal work: on this phone's own Linux and the cloud's computer, each
 * for what suits it, or in the cloud only (nothing is run on the phone then, and its battery and
 * storage are left alone). Kept on the phone.
 */
object WorkPlace {
    enum class Choice(val id: String, val label: String, val what: String) {
        Both("both", "Phone and cloud", "Works on your files here on the phone, and uses the cloud for heavy jobs."),
        Cloud("cloud", "Cloud only", "Runs nothing on the phone. Your phone’s folders are still opened when you ask."),
    }

    private const val PREFS = "pervestiga"
    private const val KEY = "work_place"
    private val _current = MutableStateFlow(Choice.Both)
    val current: StateFlow<Choice> = _current.asStateFlow()

    fun load(context: Context) {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        _current.value = Choice.entries.firstOrNull { it.id == id } ?: Choice.Both
    }

    fun set(context: Context, choice: Choice) {
        _current.value = choice
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, choice.id).apply()
    }
}
