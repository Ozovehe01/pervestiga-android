package app.pervestiga.run

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pervestiga.data.PhoneStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The question before a cell the user runs goes to the cloud, one at a time: the machine, the time limit and
 * what the run counts as. Shown over whatever is on the screen (ui/CloudDialog.kt). The Assistant's runs
 * aren't asked about here: what it may use is agreed in its conversation.
 */
object CloudQuestions {
    /** [why]: what sends the cell to the cloud, when it was to run on the phone. */
    class Question(val language: String, val code: String, val why: String?) { internal val answer = CompletableDeferred<String?>() }

    var current by mutableStateOf<Question?>(null)
        private set
    private val one = Mutex()

    /** The code to run, with what was chosen at its top; null when they said no. */
    suspend fun ask(language: String, code: String, why: String? = null): String? = one.withLock {
        val q = Question(language, code, why)
        current = q
        try { q.answer.await() } finally { current = null }
    }

    fun answer(q: Question, code: String?) { q.answer.complete(code) }

    private const val KEY = "ask_cloud"
    private val prefs get() = PhoneStore.context.getSharedPreferences("pervestiga", Context.MODE_PRIVATE)
    /** Off with "Don’t ask again"; "Run in cloud…" in a cell's menu still asks, and turns it on again. */
    var on: Boolean
        get() = prefs.getBoolean(KEY, true)
        set(v) = prefs.edit().putBoolean(KEY, v).apply()

    /** Why a cell that needs [libraries] can't stay on the phone. */
    fun lacks(libraries: List<String>) = "It needs ${libraries.take(3).joinToString(", ")}, which ${if (libraries.size == 1) "isn’t" else "aren’t"} on this phone."
}
