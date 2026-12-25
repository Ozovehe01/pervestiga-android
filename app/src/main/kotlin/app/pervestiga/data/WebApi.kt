package app.pervestiga.data

import app.pervestiga.BuildConfig
import app.pervestiga.core.AgentReply
import app.pervestiga.core.AgentRequest
import app.pervestiga.core.BackgroundRun
import app.pervestiga.core.FixAnswer
import app.pervestiga.core.FixRequest
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.SeeReply
import app.pervestiga.core.SeeRequest
import app.pervestiga.core.ServerRunResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The web app's API routes, called with the user's Supabase access token as a Bearer header:
// /api/run (a server run the request waits for), /api/runs (every server language in the background, up to a day,
// followed by GET /api/runs/{id}, stopped by DELETE), /api/fix and /api/assistant (on the user's own
// connected AI), and /api/agent (one step of the voice agent; the
// words themselves come from the phone's own speech recognition, voice/Speech.kt). The server checks every limit (the day's GPU runs); the app shows its answer.

/** A route's own words that come with something to offer: "hf" (Connect Hugging Face), "hf-jobs" (allow runs on their account there), "spend" (a yes to at most [amount] dollars). */
class OfferException(message: String, val offer: String, val amount: Double? = null) : FriendlyException(message)

/** The AI's own limit, said in the route's words: the agent waits out one that clears within a minute or two. */
class LimitNotice(message: String, override val retryAfter: Double?) : FriendlyException(message), app.pervestiga.core.StatusFailure {
    override val status: Int get() = 429
    override val code: String get() = "notice"
}

@Serializable
private data class DeleteAccountBody(val confirm: String)

@Serializable
data class DeletedAccount(val deleted: Boolean = false)

@Serializable
private data class RunBody(val language: String, val code: String, val agent: AgentRunBody? = null)

@Serializable
private data class BackgroundBody(val language: String, val code: String, val cellId: String? = null, val agent: AgentRunBody? = null, val spendOk: Double? = null)

/** A run the Assistant started: whether the user agreed to GPU use for its request (the server refuses a GPU run without it). */
@Serializable
private data class AgentRunBody(val gpuOk: Boolean)

@Serializable
private data class ConnectBody(val provider: String, val nonce: String)

@Serializable
private data class ConnectLink(val url: String)

@Serializable
private data class FinishBody(val r: String)

@Serializable
data class FinishAnswer(val provider: String)

/** Hugging Face as Settings shows it: connected or not, as whom, and how (signed in or a pasted token). */
@Serializable
data class HfStatus(val hf: Boolean = false, val hfUser: String? = null, val hfBy: String? = null, val hfRemoved: Boolean = false, /** The account runs may be started on, when the user allowed it. */ val hfJobs: String? = null)

/** Said once the server finds Pervestiga's access was removed on Hugging Face itself (the web's dataset-keys.tsx). */
const val HF_REMOVED = "Pervestiga’s access was removed on Hugging Face, so it’s disconnected here too. Connect again to use gated and private models."

/**
 * The account's own counts (GET /api/usage), each with its limit: AI requests in the last 24 hours,
 * AI credits this month (a credit is one US cent of what Claude charged), GPU runs today.
 */
@Serializable
data class Usage(
    @kotlinx.serialization.SerialName("ai_own_24h") val aiOwn24h: Int = 0,
    @kotlinx.serialization.SerialName("ai_oldest_at") val aiOldestAt: String? = null,
    @kotlinx.serialization.SerialName("ai_credits_month") val aiCreditsMonth: Double = 0.0,
    @kotlinx.serialization.SerialName("ai_month_resets_at") val aiMonthResetsAt: String? = null,
    @kotlinx.serialization.SerialName("server_runs_24h") val gpuRuns24h: Int = 0,
    @kotlinx.serialization.SerialName("ai_per_day") val aiPerDay: Int = 100,
    @kotlinx.serialization.SerialName("ai_extra_per_day") val aiExtraPerDay: Int? = null,
    @kotlinx.serialization.SerialName("ai_credits_per_month") val aiCreditsPerMonth: Int = 1000,
    @kotlinx.serialization.SerialName("gpu_runs_per_day") val gpuRunsPerDay: Int = 20,
    @kotlinx.serialization.SerialName("gpu_extra_per_day") val gpuExtraPerDay: Int? = null,
) {
    /** Effective daily AI request limit (accounts for per-account extra quota, matching web usage.tsx). */
    val effectiveAiPerDay: Int get() = maxOf(aiPerDay, aiExtraPerDay ?: 0)
    /** Effective daily GPU run limit (accounts for per-account extra quota, matching web usage.tsx). */
    val effectiveGpuPerDay: Int get() = maxOf(gpuRunsPerDay, gpuExtraPerDay ?: 0)
}

@Serializable
private data class HfTokenBody(@kotlinx.serialization.SerialName("hf_token") val hfToken: String)

/** Empty when GitHub isn't connected. */
@Serializable
class GitHubKeyAnswer(val token: String? = null, val login: String? = null, val id: Long? = null, val repos: List<String> = emptyList())

@Serializable
private data class OkAnswer(val ok: Boolean = true)

object WebApi {
    private val http = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 310_000 // the run and agent routes may live 300 s
            socketTimeoutMillis = 310_000
            connectTimeoutMillis = 20_000
        }
    }

    private suspend fun <B, T> post(path: String, body: B, inSer: KSerializer<B>, outSer: KSerializer<T>): T =
        call(HttpMethod.Post, path, Backend.json.encodeToString(inSer, body), outSer)

    private suspend fun requireToken(): String =
        Backend.accessToken() ?: if (Backend.renewing()) throw java.io.IOException("the login couldn't be renewed yet: no connection")
        else if (Backend.renewSession()) Backend.accessToken() ?: signInFirst() else signInFirst()

    /** Nobody is signed in, or the login has ended. */
    private fun signInFirst(): Nothing =
        if (Offline.remembered != null) throw DataError("Sign in first", status = 401) else throw app.pervestiga.core.FriendlyException("Sign in to your Pervestiga account first.")

    private suspend fun <T> call(method: HttpMethod, path: String, body: String?, outSer: KSerializer<T>): T {
        val res = send(method, path, body, requireToken())
        // A login that ran out a moment ago (the app was in the background) is renewed and the call made again, once.
        if (res.status.value == 401 && Backend.renewSession()) {
            val fresh = Backend.accessToken() ?: throw DataError("Sign in first", status = 401)
            return answer(path, send(method, path, body, fresh), outSer)
        }
        return answer(path, res, outSer)
    }

    private suspend fun send(method: HttpMethod, path: String, body: String?, token: String): HttpResponse =
        http.request(BuildConfig.WEB_URL + path) {
            this.method = method
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.CacheControl, "no-store")
            header("x-pervestiga-model", AiModel.current.value.id)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

    /** A route's answer: its JSON, or the error it stands for (thrown). */
    private suspend fun <T> answer(path: String, res: HttpResponse, outSer: KSerializer<T>): T {
        val text = res.bodyAsText()
        if (!res.status.isSuccess()) {
            // {error: text for the user, code: kind or "notice" (the route's own text), retryAfter: seconds}
            val o = runCatching { Backend.json.parseToJsonElement(text).jsonObject }.getOrNull()
            val error = runCatching { o?.get("error")?.jsonPrimitive?.content }.getOrNull()
            val code = runCatching { o?.get("code")?.jsonPrimitive?.content }.getOrNull()
            val offer = runCatching { o?.get("offer")?.jsonPrimitive?.content }.getOrNull()
            val retryAfter = runCatching { o?.get("retryAfter")?.jsonPrimitive?.content?.toDouble() }.getOrNull()
                ?: res.headers["retry-after"]?.toDoubleOrNull()
            if (code == "notice" && !error.isNullOrBlank()) throw when {
                offer != null -> OfferException(error, offer, runCatching { o?.get("amount")?.jsonPrimitive?.content?.toDouble() }.getOrNull())
                res.status.value == 429 -> LimitNotice(error, retryAfter)
                else -> FriendlyException(error)
            }
            throw DataError("$path answered ${res.status.value}", status = res.status.value, code = code, retryAfter = retryAfter)
        }
        return Backend.json.decodeFromString(outSer, text)
    }

    suspend fun runOnServer(language: String, code: String): ServerRunResponse =
        post("/api/run", RunBody(language, code), RunBody.serializer(), ServerRunResponse.serializer())

    /** The Assistant's try_code on the server: one short run (/api/run, its 4-minute cap), never on a GPU. */
    suspend fun scratchOnServer(language: String, code: String): ServerRunResponse =
        post("/api/run", RunBody(language, code, AgentRunBody(false)), RunBody.serializer(), ServerRunResponse.serializer())

    /** Starts a background server run of [cellId]'s code; it goes on if the app closes. [spendOk]: the most, in dollars, the user agreed to for a run on their own account. */
    suspend fun startRun(language: String, code: String, cellId: String?, agentGpuOk: Boolean? = null, spendOk: Double? = null): BackgroundRun =
        post("/api/runs", BackgroundBody(language, code, cellId, agentGpuOk?.let { AgentRunBody(it) }, spendOk), BackgroundBody.serializer(), BackgroundRun.serializer())

    /** A background run as it is now; null when it's no longer there (404). */
    suspend fun backgroundRun(id: String): BackgroundRun? = try {
        call(HttpMethod.Get, "/api/runs/$id", null, BackgroundRun.serializer())
    } catch (e: DataError) {
        if (e.status == 404) null else throw e
    }

    /** A link that starts connecting [provider] ("hf", "hf-jobs") in the browser, bound to this user and [nonce]. */
    suspend fun connectLink(provider: String, nonce: String): String =
        post("/api/connect/app", ConnectBody(provider, nonce), ConnectBody.serializer(), ConnectLink.serializer()).url

    /** Saves what the browser tab returned with (sealed to this user); answers which provider it was. */
    suspend fun connectFinish(r: String): FinishAnswer = post("/api/connect/finish", FinishBody(r), FinishBody.serializer(), FinishAnswer.serializer())

    suspend fun hfStatus(): HfStatus = call(HttpMethod.Get, "/api/data-keys", null, HfStatus.serializer())

    /** Takes back the permission to start runs on the user's own Hugging Face account. */
    suspend fun disallowOwnRuns() { call(HttpMethod.Delete, "/api/data-keys?what=jobs", null, OkAnswer.serializer()) }

    /** Saves a manually pasted Hugging Face Read token (matching web's saveHfToken). */
    suspend fun saveHfToken(token: String) {
        post("/api/data-keys", HfTokenBody(token.trim()), HfTokenBody.serializer(), OkAnswer.serializer())
    }

    /** Deletes the signed-in account and everything in it, for good (the web's DELETE /api/account). */
    suspend fun deleteAccount(confirm: String): DeletedAccount =
        call(HttpMethod.Delete, "/api/account", Backend.json.encodeToString(DeleteAccountBody.serializer(), DeleteAccountBody(confirm)), DeletedAccount.serializer())

    suspend fun usage(): Usage = call(HttpMethod.Get, "/api/usage", null, Usage.serializer())

    /** Adds a file from a public https address to the Data library (the server downloads it, /api/data/fetch). */
    suspend fun dataFetch(url: String, name: String? = null): AddedData =
        post("/api/data/fetch", FetchBody(url, name), FetchBody.serializer(), AddedData.serializer())

    /** Find datasets: one search across public data platforms (/api/data/search). */
    suspend fun dataSearch(q: String): FoundDatasets =
        call(HttpMethod.Get, "/api/data/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"), null, FoundDatasets.serializer())

    /** The Assistant's find_papers: one search across open paper indexes (/api/papers/search). */
    suspend fun papers(q: String, since: Int?): app.pervestiga.core.PaperFind =
        call(HttpMethod.Get, "/api/papers/search?q=" + java.net.URLEncoder.encode(q, "UTF-8") + (since?.let { "&since=$it" } ?: ""), null, app.pervestiga.core.PaperFind.serializer())

    /** A found dataset's data files, each with its download address. */
    suspend fun dataFiles(source: String, id: String): FoundFiles =
        call(HttpMethod.Get, "/api/data/search?source=$source&id=" + java.net.URLEncoder.encode(id, "UTF-8"), null, FoundFiles.serializer())

    @Serializable private data class PlanBody(val language: String, val code: String)

    /** What a server run of this code would get and cost; starts nothing. */
    suspend fun runPlan(language: String, code: String): app.pervestiga.core.RunPlan =
        post("/api/runs/plan", PlanBody(language, code), PlanBody.serializer(), app.pervestiga.core.RunPlan.serializer())

    /** Stops a background run; answers the run as it ended. */
    suspend fun stopRun(id: String): BackgroundRun = call(HttpMethod.Delete, "/api/runs/$id", null, BackgroundRun.serializer())

    suspend fun fix(request: FixRequest): FixAnswer =
        post("/api/fix", request, FixRequest.serializer(), FixAnswer.serializer())

    @Serializable private data class RefreshBody(val tokens: List<String>)
    @Serializable private data class InviteBody(val noteId: String, val username: String)
    @Serializable data class Invited(val username: String = "")

    /** Invites someone to a shared note through the web, which also alerts their browsers. */
    suspend fun shareInvite(noteId: String, username: String): Invited =
        post("/api/share/invite", InviteBody(noteId, username), InviteBody.serializer(), Invited.serializer())

    /** The owner changed a shared link: the web drops its cached shared page now (answers 204, no body). */
    suspend fun shareRefresh(tokens: List<String>) {
        val token = Backend.accessToken() ?: return
        send(HttpMethod.Post, "/api/share/refresh", Backend.json.encodeToString(RefreshBody.serializer(), RefreshBody(tokens.take(4))), token)
    }

    /** Tool calls go as the web's schema reads them: fields a call doesn't have are left out. */
    private val agentJson = Json(Backend.json) { explicitNulls = false }

    /** One step of the voice agent: the calls to make next. */
    suspend fun agentStep(request: AgentRequest): AgentReply =
        call(HttpMethod.Post, "/api/agent", agentJson.encodeToString(AgentRequest.serializer(), request), AgentReply.serializer())

    /** One question to the cloud's machine (core CloudMachine). Its own words come as they are. */
    suspend fun machine(ask: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonElement = try {
        call(HttpMethod.Post, "/api/machine", ask.toString(), kotlinx.serialization.json.JsonElement.serializer())
    } catch (e: DataError) {
        throw FriendlyException(Accounts.message(e, "run_server"))
    } catch (e: java.io.IOException) {
        throw app.pervestiga.core.Unreached(Accounts.message(e, "run_server"))
    }

    private fun words(vararg fields: Pair<String, Any>) = kotlinx.serialization.json.buildJsonObject {
        fields.forEach { (k, v) -> put(k, if (v is Boolean) kotlinx.serialization.json.JsonPrimitive(v) else kotlinx.serialization.json.JsonPrimitive("$v")) }
    }.toString()

    /** The GitHub connection as the web keeps it, read or changed (never the key). */
    suspend fun github(method: String, vararg fields: Pair<String, Any>): app.pervestiga.core.GitHubStatus =
        call(HttpMethod.parse(method), "/api/github", if (method == "POST") words(*fields) else null, app.pervestiga.core.GitHubStatus.serializer())
    suspend fun githubSave(repo: String, private: Boolean): app.pervestiga.core.GitHubRepo =
        call(HttpMethod.Post, "/api/github", words("op" to "save", "repo" to repo, "private" to private), app.pervestiga.core.GitHubRepo.serializer())
    @Serializable private data class Repos(val repos: List<String> = emptyList())
    suspend fun githubRepos(): List<String> = call(HttpMethod.Post, "/api/github", words("op" to "repos"), Repos.serializer()).repos
    /** The user's own key, for the phone's gate (data/GitHub.kt): held in memory only. */
    suspend fun githubKey(): GitHubKeyAnswer = call(HttpMethod.Get, "/api/github/token", null, GitHubKeyAnswer.serializer())

    /**
     * The user's notes closest in meaning (the note-search Edge Function, as the web calls it), closest
     * first: to the words, or with none to [note] itself. Empty when it can't answer within 8 s
     * (offline, or a new account still being embedded): find_notes then uses the word search alone.
     */
    suspend fun closeInMeaning(query: String, note: String): List<String> = runCatching {
        kotlinx.coroutines.withTimeoutOrNull(8_000) {
            val token = Backend.accessToken() ?: return@withTimeoutOrNull emptyList()
            val body = kotlinx.serialization.json.buildJsonObject {
                if (query.isNotBlank()) put("query", kotlinx.serialization.json.JsonPrimitive(query.trim()))
                put("note", kotlinx.serialization.json.JsonPrimitive(note))
            }
            val res = http.request(BuildConfig.SUPABASE_URL + "/functions/v1/note-search") {
                method = HttpMethod.Post
                header(HttpHeaders.Authorization, "Bearer $token")
                header("apikey", BuildConfig.SUPABASE_ANON_KEY)
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
            if (!res.status.isSuccess()) return@withTimeoutOrNull emptyList()
            Backend.json.parseToJsonElement(res.bodyAsText()).jsonObject["matches"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }
        } ?: emptyList()
    }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else emptyList() }

    /** What the user's lab storage holds (the Models library, GET /api/lab); takes a few seconds. */
    suspend fun labList(): List<app.pervestiga.core.LabEntry> = call(HttpMethod.Get, "/api/lab", null, app.pervestiga.core.LabList.serializer()).entries

    /** A short-lived private link (30 min) that downloads one lab model; a folder comes zipped. */
    suspend fun labDownload(path: String, kind: String): String =
        post("/api/lab/download", LabDownloadBody(path, kind), LabDownloadBody.serializer(), LabLink.serializer()).url

    /** Runs a text-generation model from the lab on a GPU with [prompt] (one of the day's GPU runs). */
    suspend fun labTry(path: String, kind: String, base: String?, prompt: String): LabReply =
        post("/api/lab/try", LabTryBody(path, kind, base?.takeIf { it.isNotEmpty() }, prompt), LabTryBody.serializer(), LabReply.serializer())

    /** Pushes a lab model to a repo on the user's Hugging Face account (/api/lab/push); OfferException "hf" when it needs connecting. */
    suspend fun labPush(e: app.pervestiga.core.LabEntry, repo: String, private: Boolean): LabPushed =
        post("/api/lab/push", LabPushBody(e.path, e.kind, e.base?.takeIf { it.isNotEmpty() }, e.generates, repo, private), LabPushBody.serializer(), LabPushed.serializer())

    /** Find models: Hugging Face's public models, most downloaded first (/api/lab/models). */
    suspend fun labModels(query: String, task: String?): List<app.pervestiga.core.FoundModel> =
        call(HttpMethod.Get, "/api/lab/models?q=" + java.net.URLEncoder.encode(query, "UTF-8") + (task?.let { "&task=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""), null, app.pervestiga.core.FoundModels.serializer()).models

    /** Get: copies a Hugging Face model into the lab (/api/lab/get); where it went and its size. */
    suspend fun labGet(repo: String): LabGot = post("/api/lab/get", LabGetBody(repo), LabGetBody.serializer(), LabGot.serializer())

    /** The seer (the web's /api/see): what a run's pictures show. */
    suspend fun see(request: SeeRequest): SeeReply =
        call(HttpMethod.Post, "/api/see", agentJson.encodeToString(SeeRequest.serializer(), request), SeeReply.serializer())
}


@kotlinx.serialization.Serializable data class FetchBody(val url: String, val name: String? = null)
@kotlinx.serialization.Serializable data class AddedData(val name: String, val size: Long = 0)
@kotlinx.serialization.Serializable data class FoundDataset(val source: String, val id: String, val title: String, val detail: String = "", val page: String = "")
@kotlinx.serialization.Serializable data class FoundDatasets(val results: List<FoundDataset> = emptyList(), val missed: List<String> = emptyList())
@kotlinx.serialization.Serializable data class FoundFile(val name: String, val size: Long = 0, val url: String)
@kotlinx.serialization.Serializable data class FoundFiles(val files: List<FoundFile> = emptyList())

/** The platforms Find datasets searches, as the user reads them (the web's SOURCE_NAMES). */
val DATA_SOURCES = linkedMapOf("hf" to "Hugging Face", "zenodo" to "Zenodo", "openml" to "OpenML", "dataverse" to "Harvard Dataverse", "figshare" to "figshare")

@kotlinx.serialization.Serializable data class LabDownloadBody(val path: String, val kind: String)
@kotlinx.serialization.Serializable data class LabLink(val url: String)
@kotlinx.serialization.Serializable data class LabTryBody(val path: String, val kind: String, val base: String? = null, val prompt: String)
/** A try's answer: the model's reply, or why it didn't get one, and how long it took. */
@kotlinx.serialization.Serializable data class LabReply(val reply: String? = null, val error: String? = null, val ms: Long = 0)
@kotlinx.serialization.Serializable data class LabPushBody(val path: String, val kind: String, val base: String? = null, val generates: Boolean? = null, val repo: String, val private: Boolean)
/** Where a push went: "user/name", and its page on huggingface.co. */
@kotlinx.serialization.Serializable data class LabPushed(val repo: String, val url: String)
@kotlinx.serialization.Serializable data class LabGetBody(val repo: String)
@kotlinx.serialization.Serializable data class LabGot(val path: String, val bytes: Long = 0)
