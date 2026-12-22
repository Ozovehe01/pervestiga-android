package app.pervestiga.run

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The question before a run that costs the user money (the web's spend-dialog.tsx), one at a time.
 * Shown over whatever is on the screen (ui/Spend.kt), since the cell asking may not be.
 */
object SpendQuestions {
    class Question(val text: String) { internal val answer = CompletableDeferred<Boolean>() }

    var current by mutableStateOf<Question?>(null)
        private set
    private val one = Mutex()

    suspend fun ask(text: String): Boolean = one.withLock {
        val q = Question(text)
        current = q
        try { q.answer.await() } finally { current = null }
    }

    fun answer(q: Question, yes: Boolean) { q.answer.complete(yes) }
}
