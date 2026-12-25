package app.pervestiga.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Notes, cells and the terminal work without an account. What needs one (the Assistant, runs in the
 * cloud, sync and sharing) asks for it as it is used: the sign-in opens over the screen (MainActivity),
 * and what was asked for goes on once it is done.
 */
object SignIn {
    const val ASSISTANT = "Sign in to use the Assistant."
    const val CLOUD = "Sign in to run cells in the cloud."
    const val SYNC = "Sign in to sync notes with your account."
    const val SHARE = "Sign in to share a note."
    const val DATA = "Sign in to use your datasets."
    const val MODELS = "Sign in to use your models."
    const val PLAIN = "Notes, cells and the terminal work without an account."
    const val ANY = "Sign in for the Assistant, the cloud and sync."

    private val _asked = MutableStateFlow<String?>(null)
    /** Why the sign-in is open; null when it isn't. */
    val asked: StateFlow<String?> = _asked.asStateFlow()
    private var then: (() -> Unit)? = null

    /** Does [action] now, or once signed in. */
    fun with(why: String, action: () -> Unit = {}) {
        if (Backend.signedIn()) return action()
        then = action
        _asked.value = why
    }

    /** Whether there is an account; asks for one when there isn't. */
    fun has(why: String): Boolean = Backend.signedIn().also { if (!it) with(why) }

    /** Signed in: what was asked for goes on. */
    fun done() {
        val action = then
        close()
        action?.invoke()
    }

    fun close() { then = null; _asked.value = null }
}
