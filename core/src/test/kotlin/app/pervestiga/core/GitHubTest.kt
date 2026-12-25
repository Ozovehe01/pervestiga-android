package app.pervestiga.core

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** GitHub.kt says and does what the web's lib/ai/github.ts does (fixture github.json). */
class GitHubTest {
    private val web = Fixtures.json("github.json").jsonObject
    private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.s(k: String) = this[k].text()

    @Test fun names() = web["names"]!!.jsonArray.map { it.jsonObject }.forEach { n ->
        assertEquals(n.s("n"), n.s("repo"), repoName(n.s("n")!!))
        assertEquals(n.s("n"), n.s("slug"), repoSlug(n.s("n")!!))
    }

    @Test fun whatGitAsks() {
        web["asks"]!!.jsonArray.map { it.jsonObject }.forEach { a ->
            val want = (a["is"] as? JsonObject)?.let { GitAsk(it.s("repo")!!, it.s("to")!!, it["writes"]!!.jsonPrimitive.boolean) }
            assertEquals(a.toString(), want, gitAsk(a.s("method")!!, a.s("path")!!, a.s("service")))
        }
        assertEquals(web.s("notAllowed"), notAllowed("ada/notes"))
        assertEquals(web.s("config"), gitConfig("http://127.0.0.1:1/s/", GitUser("Ada", 7)))
    }

    @Test fun theCodeToTypeOnGitHub() {
        assertEquals("AB12-CD34", gitHubCode("Installing gh\n\n! First copy your one-time code: AB12-CD34\nOpen this URL to continue in your web browser: https://github.com/login/device\n"))
        assertEquals("AB12-CD34", gitHubCode("! First copy your one-time code: \u001b[0;1;39mAB12-CD34\u001b[0m\r\n"))
        assertEquals(null, gitHubCode("! First copy your one-time code: AB12-"))
    }

    @Test fun theCommands() {
        web["saves"]!!.jsonArray.map { it.jsonObject }.forEach { s ->
            val c = saveCommand(s.s("folder")!!, s.s("repo")!!, s.s("message")!!, s["install"]?.jsonPrimitive?.boolean == true, s["skip"]?.jsonArray?.map { it.text()!! }.orEmpty())
            assertEquals(s.s("command"), c)
            assertEquals(s.s("shown"), commandShown(c))
        }
        assertEquals(web.s("opened"), openCommand("ada/notes", true))
    }

    @Test fun theAssistantAsks() = web["calls"]!!.jsonArray.map { it.jsonObject }.forEach { c ->
        val a = c["call"]!!.jsonObject
        val (result, action) = askToSave(AgentCall("save_to_github", folder = a.s("folder"), repo = a.s("repo"), message = a.s("message"), where = a.s("where")))
        assertEquals(c.s("result"), result)
        assertEquals(c.s("text"), action.text)
        val d = c["detail"]!!.jsonObject
        val kept = action.kept()
        assertEquals(listOf("github", d.s("folder"), d.s("repo"), d.s("message"), d.s("where")), kept.detail!!.let { listOf(it.kind, it.folder, it.repo, it.message, it.where) })
        assertEquals(action, kept.shown())
    }
}
