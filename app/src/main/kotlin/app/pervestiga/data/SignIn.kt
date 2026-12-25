package app.pervestiga.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Notes, cells and the terminal work without an account. What needs one (the Assistant, runs in the
 * cloud, keeping notes there and sharing) asks for it as it is used: the sign-in opens over the screen (MainActivity),
 * and what was asked for goes on once it is done.
 */
object SignIn {
    const val ASSISTANT = "Sign in to use the Assistant."
    const val CLOUD = "Sign in to run cells in the cloud."
    const val TERMINAL = "Sign in to use the cloud terminal."
    /** Joining Pervestiga cloud, and coming back to it. */
    const val STORE = "Projects and notes on every device. Free for now."
    const val BACK = "Welcome back to Pervestiga cloud."
    const val SHARE = "Sign in to share a note."
    const val DATA = "Sign in to use your datasets."
    const val MODELS = "Sign in to use your models."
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
