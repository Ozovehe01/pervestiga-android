package app.pervestiga.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/** shell_lines.json holds the web's own answers (lib/run/shell-lines.ts). */
class ShellLinesTest {
    private val f = Fixtures.json("shell_lines.json").jsonObject

    @Test fun `the same lines are for the shell as on the web`() {
        for (c in f["cells"]!!.jsonArray.map { it.jsonObject }) {
            val code = c["code"]!!.jsonPrimitive.content
            val got = shellLines(code)
            assertEquals(code, c["all"]!!.jsonArray.map { it.jsonPrimitive.int }, got.all)
            assertEquals(code, c["needs"]!!.jsonArray.map { it.jsonPrimitive.int }, got.needs)
            assertEquals(code, c["typed"]!!.jsonArray.map { it.jsonPrimitive.int }, got.typed)
            assertEquals(code, c["command"] as? JsonObject, terminalCommand(code)?.let { buildJsonObject { put("commands", it.commands); put("line", it.line); put("message", it.message) } })
            assertEquals(code, c["whole"]!!.jsonPrimitive.boolean, got.whole)
            assertEquals(code, c["plain"]!!.jsonPrimitive.content, withoutMagics(code))
        }
    }

    @Test fun `the same is handed to the Terminal after an error as on the web`() {
        for (g in f["given"]!!.jsonArray.map { it.jsonObject }) {
            val (code, error) = listOf("code", "error").map { g[it]!!.jsonPrimitive.content }
            assertEquals("$code / $error", g["commands"]!!.jsonPrimitive.contentOrNull, commandsFor(code, error))
        }
    }

    @Test fun `a cell with one runs on the server`() {
        assertEquals(listOf("notebook commands"), serverOnlyImports("import numpy\n%pip install modal"))
        assertEquals(emptyList<String>(), serverOnlyImports("import numpy\n%matplotlib inline"))
    }
}
