package app.pervestiga.data

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.pervestiga.ui.AgentSessions
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.launch

/**
 * Keeps the login going while it is needed. The login library drops it the moment the app goes to the
 * background, which would end the Assistant's work there with "Sign in first"; so the app does that
 * part itself: the login is renewed while the app is in front or the Assistant is working, rests
 * otherwise, and is read again (and renewed if it ran out) when the app is back.
 */
object SessionKeeper : DefaultLifecycleObserver {
    private var front = false

    fun init() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        Backend.scope.launch { AgentSessions.working.collect { settle() } }
    }

    override fun onStart(owner: LifecycleOwner) { front = true; settle() }
    override fun onStop(owner: LifecycleOwner) { front = false; settle() }

    private fun settle() {
        val auth = Backend.client.auth
        val needed = front || AgentSessions.working.value.isNotEmpty()
        if (!needed) auth.stopAutoRefreshForCurrentSession()
        else if (!auth.isAutoRefreshRunning) Backend.scope.launch { runCatching { auth.loadFromStorage() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } }
    }
}
