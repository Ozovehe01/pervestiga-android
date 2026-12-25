package app.pervestiga.data

import android.content.Context
import app.pervestiga.core.GitHubRepo
import app.pervestiga.core.GitHubStatus
import app.pervestiga.core.GitUser
import app.pervestiga.core.gitConfig
import app.pervestiga.engine.GitGate
import app.pervestiga.engine.GitKey
import kotlinx.coroutines.runBlocking

/**
 * The user's GitHub on this phone. The key stays on the web, sealed; the app asks for it when git in the
 * phone's Linux goes to GitHub, keeps it in memory for a few minutes, and adds it outside the Linux
 * (engine GitGate.kt). Only the account's name is kept here, for the user's name on what they save.
 */
object GitHub {
    private const val KEEP_MS = 5 * 60_000L
    private class Held(val key: GitKey?, val at: Long)
    @Volatile private var held: Held? = null
    private val prefs get() = PhoneStore.context.getSharedPreferences("github", Context.MODE_PRIVATE)

    private val gate = GitGate({
        held?.takeIf { System.currentTimeMillis() - it.at < KEEP_MS }?.let { return@GitGate it.key }
        // Not reachable: public repositories can still be read, and a push says GitHub isn't connected.
        runCatching { runBlocking { WebApi.githubKey() } }.getOrNull()?.let { k ->
            remember(k.login, k.id)
            k.token?.let { GitKey(it, k.repos.map(String::lowercase).toSet()) }.also { held = Held(it, System.currentTimeMillis()) }
        }
    })

    private fun remember(login: String?, id: Long?) {
        prefs.edit().apply { if (login == null) clear() else { if (login != prefs.getString("login", null)) remove("id"); putString("login", login); id?.let { putLong("id", it) } } }.apply()
    }

    /** git's settings in the phone's Linux. [own]: for what the user runs themselves, not the Assistant. */
    fun settings(own: Boolean = false): String = gitConfig(if (own) gate.ownBase else gate.base, prefs.getString("login", null)?.let { GitUser(it, prefs.getLong("id", 0).takeIf { n -> n > 0 }) })

    /** Whether it was connected when last heard of. */
    val wasConnected: Boolean get() = prefs.getString("login", null) != null

    private fun GitHubStatus.known() = also { held = null; remember(login, null) }
    suspend fun status(): GitHubStatus = WebApi.github("GET").also { remember(it.login, null) }
    suspend fun token(token: String): GitHubStatus = WebApi.github("POST", "op" to "token", "token" to token.trim()).known()
    suspend fun disallow(repo: String): GitHubStatus = WebApi.github("POST", "op" to "disallow", "repo" to repo).known()
    suspend fun disconnect(): GitHubStatus = WebApi.github("DELETE").known()
    /** Makes the repository if it isn't there, and lets the app save to it. */
    suspend fun save(repo: String, private: Boolean): GitHubRepo = WebApi.githubSave(repo, private).also { held = null }
    suspend fun repos(): List<String> = WebApi.githubRepos()

    /** Signing out. */
    fun forget() { held = null; prefs.edit().clear().apply() }
}
