package app.pervestiga.data

import app.pervestiga.BuildConfig
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import app.pervestiga.core.ErrorFacts
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.onPhone
import app.pervestiga.core.userText
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Sign-in, sign-up and usernames, as the web's login page: sign in by email or
// @username (login_email resolves a username only with the right password),
// sign up with a username, confirm by the emailed link (opened in the browser;
// the web's /auth/confirm finishes it), then sign in here.

object Accounts {
    private val client get() = Backend.client

    /** Where the confirmation link sends people: the web app's confirm route. */
    private val confirmUrl get() = "${BuildConfig.WEB_URL}/auth/confirm?next=%2F"

    sealed interface SignIn {
        data object Ok : SignIn
        data object Unconfirmed : SignIn
        data object Wrong : SignIn
        data class Failed(val message: String) : SignIn
    }

    /** The account email for a username, or null when the username/password pair is wrong. */
    suspend fun emailForUsername(username: String, password: String): String? {
        val res = client.postgrest.rpc("login_email", buildJsonObject { put("username", username); put("password", password) })
        val v = Backend.json.parseToJsonElement(res.data)
        return if (v is JsonPrimitive && v !is JsonNull) v.content.ifEmpty { null } else null
    }

    suspend fun signIn(email: String, password: String): SignIn = try {
        client.auth.signInWith(Email) {
            this.email = email
            this.password = password
        }
        SignIn.Ok
    } catch (e: RestException) {
        val text = "${e.error} ${e.description.orEmpty()} ${e.message.orEmpty()}"
        when {
            text.contains("not_confirmed", true) || text.contains("not confirmed", true) -> SignIn.Unconfirmed
            text.contains("invalid_credentials", true) || text.contains("Invalid login credentials", true) -> SignIn.Wrong
            else -> SignIn.Failed(message(e, "sign_in"))
        }
    }

    suspend fun usernameAvailable(name: String): Boolean {
        val res = client.postgrest.rpc("username_available", buildJsonObject { put("name", name) })
        return res.data.trim() == "true"
    }

    /** True when a confirmation email went out (no session yet); false when signed straight in. */
    suspend fun signUp(email: String, password: String, username: String): Boolean {
        client.auth.signUpWith(Email, redirectUrl = confirmUrl) {
            this.email = email
            this.password = password
            data = buildJsonObject { put("username", username) }
        }
        return client.auth.currentSessionOrNull() == null
    }

    suspend fun resend(email: String) {
        client.auth.resendEmail(OtpType.Email.SIGNUP, email)
    }

    suspend fun setUsername(name: String) = Backend.setUsername(name)

    /**
     * Sends what was changed in the notes that sync, then signs out: those leave the phone. The notes on
     * this phone alone stay as they are, with their folders and what they installed.
     */
    suspend fun signOut() {
        app.pervestiga.ui.AgentSessions.forget()
        runCatching { Offline.send() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        leave()
        GitHub.forget()
        // Without a connection the login ends here; the server's own copy of it runs out by itself.
        runCatching { client.auth.signOut() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        if (client.auth.currentSessionOrNull() != null) client.auth.clearSession()
        Offline.signedOut()
    }

    /** What runs in the notes that leave is stopped, and what isn't in their folders goes. */
    private suspend fun leave(gone: Boolean = false) {
        runCatching {
            val d = Offline.read()
            app.pervestiga.run.PhoneMachines.forget(PhoneStore.context, stay = d.notes.keys.filterTo(HashSet()) { d.onPhone(it) }, everything = gone)
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    /** True right after the user deletes their account, so Settings can confirm it. */
    val deletedNotice = kotlinx.coroutines.flow.MutableStateFlow(false)
    fun clearDeletedNotice() { deletedNotice.value = false }

    /** Deletes the account on the server (typed username as confirmation), then forgets it here and signs out. Notes on this phone alone stay. */
    suspend fun deleteAccount(confirm: String) {
        WebApi.deleteAccount(confirm)
        deletedNotice.value = true
        app.pervestiga.ui.AgentSessions.forget()
        leave(gone = true)
        GitHub.forget()
        runCatching { client.auth.signOut() }
        if (client.auth.currentSessionOrNull() != null) runCatching { client.auth.clearSession() }
        Offline.signedOut(gone = true)
    }

    /**
     * The one place an Android failure becomes text for the user: facts from the exception, then
     * the shared table (core UserMessage.kt, same as the web). The raw error goes to Logcat only.
     */
    fun message(e: Throwable, action: String? = null): String {
        val facts = facts(e)
        if (facts.friendly == null) android.util.Log.w("Pervestiga", "${action ?: "error"} failed", e)
        return userText(facts, action)
    }

    fun facts(e: Throwable): ErrorFacts = when {
        e is FriendlyException -> ErrorFacts(friendly = e.message)
        e is DataError -> ErrorFacts(status = e.status, code = e.code, message = e.message, retryAfter = e.retryAfter)
        e is RestException -> ErrorFacts(status = e.statusCode, message = "${e.error} ${e.description.orEmpty()}")
        e::class.java.simpleName.contains("Timeout") -> ErrorFacts(code = "timeout", message = e.message)
        e is java.io.IOException -> ErrorFacts(code = "network", message = e.message)
        else -> ErrorFacts(message = e.message)
    }
}
