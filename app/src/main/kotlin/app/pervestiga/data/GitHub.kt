package app.pervestiga.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.GitHubRepo
import app.pervestiga.core.GitHubStatus
import app.pervestiga.core.GitUser
import app.pervestiga.core.gitConfig
import app.pervestiga.core.repoName
import app.pervestiga.engine.GitGate
import app.pervestiga.engine.GitKey
import app.pervestiga.run.PhoneMachines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The user's GitHub, for the whole app: every note, terminal and the Assistant. They allow it on GitHub's own page
 * (PhoneMachines.askGitHub); no Pervestiga account is needed. The key is kept sealed on this phone, and added outside
 * the phone's Linux when git there goes to GitHub (engine GitGate.kt). With a Pervestiga account the cloud's machine
 * has the connection too. A sign-in made in a terminal is apart from this, and that note's alone.
 */
object GitHub {
    private const val KEEP_MS = 5 * 60_000L
    private class Held(val key: GitKey?, val at: Long)
    @Volatile private var held: Held? = null
    private val prefs get() = PhoneStore.context.getSharedPreferences("github", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** An account connected before the phone kept it itself is asked for from the web. */
    private val gate = GitGate({
        key()?.let { return@GitGate GitKey(it, repos()) }
        held?.takeIf { System.currentTimeMillis() - it.at < KEEP_MS }?.let { return@GitGate it.key }
        // Not reachable: public repositories can still be read, and a push says GitHub isn't connected.
        if (!Backend.signedIn()) null
        else runCatching { runBlocking { WebApi.githubKey() } }.getOrNull()?.let { k ->
            remember(k.login, k.id)
            k.token?.let { GitKey(it, k.repos.map(String::lowercase).toSet()) }.also { held = Held(it, System.currentTimeMillis()) }
        }
    }, ::need)

    private fun remember(login: String?, id: Long?) {
        if (key() != null) return
        prefs.edit().apply { if (login == null) clear() else { if (login != prefs.getString("login", null)) remove("id"); putString("login", login); id?.let { putLong("id", it) } } }.apply()
    }

    /** git's settings in the phone's Linux. [own]: for what the user runs themselves, not the Assistant. */
    fun settings(own: Boolean = false): String = gitConfig(if (own) gate.ownBase else gate.base, prefs.getString("login", null)?.let { GitUser(it, prefs.getLong("id", 0).takeIf { n -> n > 0 }) })

    // ------------------------------------------------------------------ the key

    @Volatile private var open: String? = null
    private fun sealing(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("github", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("github", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    @Synchronized
    internal fun key(): String? = open ?: prefs.getString("key", null)?.let { kept ->
        runCatching {
            val all = Base64.decode(kept, Base64.NO_WRAP)
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, sealing(), GCMParameterSpec(128, all, 0, 12)) }.doFinal(all, 12, all.size - 12).decodeToString()
        }.getOrNull()?.also { open = it }
    }

    /** As after the app was closed (tests). */
    internal fun closed() { open = null }

    @Synchronized
    internal fun keep(key: String, login: String, id: Long?) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, sealing()) }
        val sealed = Base64.encodeToString(c.iv + c.doFinal(key.encodeToByteArray()), Base64.NO_WRAP)
        prefs.edit().clear().putString("key", sealed).putString("login", login).apply { id?.let { putLong("id", it) } }.apply()
        open = key; held = null
    }

    /** The repositories the Assistant may save to, small letters. */
    private fun repos(): Set<String> = prefs.getStringSet("repos", null).orEmpty().toSet()
    private fun allow(repo: String, yes: Boolean) = repo.lowercase().let { r -> prefs.edit().putStringSet("repos", if (yes) repos() + r else repos() - r).apply() }

    // ------------------------------------------------------------------ connecting

    /** What was just asked of GitHub without it being connected, for the app to say (ui GitHubNeeded): saving to [repo], or opening it. */
    class Need(val repo: String, val writes: Boolean)
    private val _needed = MutableStateFlow<Need?>(null)
    val needed: StateFlow<Need?> = _needed.asStateFlow()
    private val saidNo = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** What the user runs always says so; the Assistant's tries say it once for a repository they answered "Not now" for. */
    internal fun need(repo: String, writes: Boolean, own: Boolean) { if (own || repo.lowercase() !in saidNo) _needed.compareAndSet(null, Need(repo, writes)) }
    fun answered(connected: Boolean) { _needed.value?.let { if (!connected) saidNo += it.repo.lowercase() }; _needed.value = null }

    /** Connecting now. [code]: to type on GitHub's page; null while it is asked for. */
    class Asking(val code: String? = null, val said: String = "")
    private val _asking = MutableStateFlow<Asking?>(null)
    val asking: StateFlow<Asking?> = _asking.asStateFlow()
    private var work: Job? = null

    /** Whether this phone can ask GitHub itself. */
    val canAsk: Boolean get() = PhoneMachines.available(PhoneStore.context)

    /** Goes on with its screen closed: the user is on GitHub's page meanwhile. */
    @Synchronized
    fun connect() {
        if (work?.isActive == true) return
        _asking.value = Asking()
        work = Backend.scope.launch {
            val said = try {
                val key = PhoneMachines.askGitHub(PhoneStore.context, { if (_asking.value?.code == null) _asking.value = Asking(said = it) }, { _asking.value = Asking(it) })
                val me = ask("GET", "/user", key) as? JsonObject
                keep(key, me.text("login") ?: throw FriendlyException("GitHub didn’t answer. Try again."), (me?.get("id") as? JsonPrimitive)?.longOrNull)
                toCloud()
                "GitHub connected."
            } catch (e: CancellationException) { _asking.value = null; throw e } catch (e: Exception) { Accounts.message(e, "load") }
            _asking.value = null
            Connections.changed(said)
        }
    }

    @Synchronized
    fun cancel() { work?.cancel(); work = null; _asking.value = null }

    /** The cloud's machine has it too, for the account it was connected under, or the first one signed in to after. */
    private suspend fun toCloud() {
        val key = key() ?: return
        if (!Backend.signedIn()) return
        val account = runCatching { Backend.userId() }.getOrNull() ?: return
        if (prefs.contains("account")) return
        val sent = try { WebApi.github("POST", "op" to "token", "token" to key).connected } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
        if (sent) prefs.edit().putString("account", account).apply()
    }
    private fun inCloud() = Backend.signedIn() && prefs.getString("account", null)?.let { it == runCatching { Backend.userId() }.getOrNull() } == true

    // ------------------------------------------------------------------ what is done with it

    /** Whether it was connected when last heard of. */
    val wasConnected: Boolean get() = prefs.getString("login", null) != null

    private fun here() = GitHubStatus(true, prefs.getString("login", null), repos().sorted(), signIn = canAsk)
    private fun GitHubStatus.known() = also { held = null; remember(login, null) }.copy(signIn = canAsk)

    suspend fun status(): GitHubStatus {
        // Connected is connected: that isn't kept waiting for the cloud to be told.
        if (key() != null) { Backend.scope.launch { toCloud() }; return here() }
        if (!Backend.signedIn()) return GitHubStatus(signIn = canAsk)
        return WebApi.github("GET").also { remember(it.login, null) }.copy(signIn = canAsk)
    }

    suspend fun disallow(repo: String): GitHubStatus {
        if (key() == null) return WebApi.github("POST", "op" to "disallow", "repo" to repo).known()
        allow(repo, false)
        if (inCloud()) WebApi.github("POST", "op" to "disallow", "repo" to repo)
        return here()
    }

    suspend fun disconnect(): GitHubStatus {
        val away = key() == null || inCloud()
        // Gone from here even when the cloud can't be reached; that is said.
        if (key() != null) forget()
        return if (away) WebApi.github("DELETE").known() else GitHubStatus(signIn = canAsk)
    }

    /** Makes the repository if it isn't there, and lets the Assistant save to it. */
    suspend fun save(asked: String, private: Boolean): GitHubRepo {
        val key = key() ?: return WebApi.githubSave(asked, private).also { held = null }
        val login = prefs.getString("login", null).orEmpty()
        val repo = repoName(asked) ?: repoName("$login/$asked") ?: throw FriendlyException("A repository’s name can hold letters, digits, dots, dashes and underscores.")
        val there = ask("GET", "/repos/$repo", key, missing = true) as? JsonObject
        if (there == null && !repo.substringBefore('/').equals(login, ignoreCase = true)) throw FriendlyException("There is no $repo that your GitHub account can open.")
        val r = there ?: ask("POST", "/user/repos", key, buildJsonObject { put("name", repo.substringAfter('/')); put("private", private); put("auto_init", false) }) as? JsonObject
        val name = r.text("full_name") ?: throw FriendlyException("GitHub didn’t answer. Try again.")
        if (r.yes("archived")) throw FriendlyException("$name is archived, so nothing can be saved to it.")
        if (there != null && (r?.get("permissions") as? JsonObject)?.yes("push") == false) throw FriendlyException("Your GitHub account can open $name but not change it.")
        allow(name, true)
        if (inCloud()) try { WebApi.githubSave(name, private) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* the phone's own way is ready */ }
        return GitHubRepo(name, r.text("html_url") ?: "https://github.com/$name", there == null, r.yes("private"))
    }

    /** The repositories the user last worked on, theirs and those they help with. */
    suspend fun recent(): List<String> {
        val key = key() ?: return WebApi.githubRepos()
        return (ask("GET", "/user/repos?per_page=100&sort=pushed", key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject).text("full_name") }
    }

    /** Disconnected on this phone. */
    fun forget() { cancel(); synchronized(this) { open = null; held = null; prefs.edit().clear().apply() } }

    /** Signing out of Pervestiga: what the phone itself is connected to stays, and goes to no other account. */
    fun signedOut() { if (key() == null) forget() else if (!prefs.contains("account")) prefs.edit().putString("account", "").apply() }

    private fun JsonObject?.text(k: String) = (this?.get(k) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject?.yes(k: String) = (this?.get(k) as? JsonPrimitive)?.booleanOrNull == true

    /** [missing]: what isn't there is null, not a failure. */
    private suspend fun ask(method: String, path: String, key: String, body: JsonObject? = null, missing: Boolean = false): JsonElement? = withContext(Dispatchers.IO) {
        val c = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 20_000; c.readTimeout = 30_000
            for ((k, v) in mapOf("authorization" to "Bearer $key", "accept" to "application/vnd.github+json", "x-github-api-version" to "2022-11-28", "user-agent" to "Pervestiga")) c.setRequestProperty(k, v)
            if (body != null) { c.doOutput = true; c.setRequestProperty("content-type", "application/json"); c.outputStream.use { it.write(body.toString().encodeToByteArray()) } }
            val status = c.responseCode
            val text = (if (status >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            when {
                status < 400 -> json.parseToJsonElement(text)
                status == 404 && missing -> null
                status == 401 -> { if (key == key()) forget(); throw FriendlyException("GitHub no longer accepts this connection. Connect it again.") }
                else -> throw FriendlyException("GitHub said no: " + ((runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull().text("message"))?.trimEnd('.') ?: "error $status") + ".")
            }
        } catch (e: IOException) { throw FriendlyException("GitHub can’t be reached. Check your connection and try again.") } finally { c.disconnect() }
    }
}
