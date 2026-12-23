package app.pervestiga.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice agent: agent.json holds the web's own answers (lib/ai/agent.ts); the loop runs on a fake note. */
class AgentTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val f = Fixtures.json("agent.json").jsonObject
    private fun s(e: JsonElement?) = e!!.jsonPrimitive.content
    private val cell = Cell.serializer()

    @Test fun loopLimitsAndWordsMatchTheWeb() {
        val l = f["loop"]!!.jsonObject
        val p = l["patience"]!!.jsonObject
        assertEquals(AgentPatience.WAITS_S, p["waitsS"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(AgentPatience.MAX_TRIES, p["maxTries"]!!.jsonPrimitive.int)
        assertEquals(AgentPatience.LIMIT_TRIES, p["limitTries"]!!.jsonPrimitive.int)
        assertEquals(AgentPatience.MAX_LIMIT_WAIT_S, p["maxLimitWaitS"]!!.jsonPrimitive.int)
        assertEquals(AgentPatience.MAX_STEPS, p["maxSteps"]!!.jsonPrimitive.int)
        val c = l["checks"]!!.jsonObject
        assertEquals(AgentChecks.NUDGES, c["nudges"]!!.jsonPrimitive.int)
        assertEquals(AgentChecks.CHECKS, c["checks"]!!.jsonPrimitive.int)
        val live = l["live"]!!.jsonObject
        assertEquals(Live.MAX_RESULT_CHARS, live["maxResultChars"]!!.jsonPrimitive.int)
        assertEquals(Live.MAX_CHARS, live["maxChars"]!!.jsonPrimitive.int)
        assertEquals(Live.MAX_KEPT_CHARS, live["maxKeptChars"]!!.jsonPrimitive.int)
        assertEquals(SEE_AT_START, l["seeAtStart"]!!.jsonPrimitive.int)
        val t = l["texts"]!!.jsonObject
        assertEquals(s(t["noCall"]), NO_CALL_RESULT)
        assertEquals(s(t["slow"]), SLOW_RESULT)
        assertEquals(s(t["cut"]), CUT_RESULT)
    }

    @Test fun steeringMatchesTheWeb() {
        val g = f["steer"]!!.jsonObject
        assertEquals(s(g["wrote"]), wroteNote("use a random forest"))
        assertEquals(s(g["notMade"]), NOT_MADE)
        assertEquals(s(g["cutShort"]), CUT_SHORT)
        assertEquals(g["canCut"]!!.jsonArray.map { s(it) }.toSet(), CAN_CUT)
        for (k in g["whole"]!!.jsonArray.map { it.jsonObject }) assertEquals(s(k["expected"]), wholeRequest(s(k["request"]), k["said"]!!.jsonArray.map { s(it) }))
    }

    @Test fun pendingMatchesTheWeb() {
        for (k in f["pending"]!!.jsonArray.map { it.jsonObject }) {
            val ids = (k["ids"] as? kotlinx.serialization.json.JsonArray)?.map { s(it) }
            val got = pendingOf(ids, k["calls"]!!.jsonPrimitive.int, k["results"]!!.jsonArray.map { s(it) })
            val e = k["expected"]!!.jsonObject
            assertEquals(e["results"]!!.jsonArray.map { r -> r.jsonObject.let { LiveResult(s(it["id"]), s(it["text"])) } }, got.results)
            assertEquals(e["notes"]!!.jsonArray.map { s(it) }, got.notes)
        }
    }

    @Test fun limitsMatchTheWeb() {
        val l = f["limits"]!!.jsonObject
        assertEquals(AgentLimits.STEPS, l["steps"]!!.jsonPrimitive.int)
        assertEquals(AgentLimits.CALLS_PER_STEP, l["callsPerStep"]!!.jsonPrimitive.int)
        assertEquals(AgentLimits.MAX_CODE_CHARS, l["maxCodeChars"]!!.jsonPrimitive.int)
        assertEquals(AgentLimits.MAX_RESULT_CHARS, l["maxResultChars"]!!.jsonPrimitive.int)
        assertEquals(AgentLimits.MAX_HISTORY_CODE_CHARS, l["maxHistoryCodeChars"]!!.jsonPrimitive.int)
        assertEquals(AgentLimits.MAX_MESSAGE_CHARS, l["maxMessageChars"]!!.jsonPrimitive.int)
    }

    @Test fun theNoteIsReadWithNumberedCellsLikeTheWeb() {
        f["context"]!!.jsonArray.forEach { c ->
            val k = c.jsonObject
            val cells = json.decodeFromJsonElement(ListSerializer(cell), k["cells"]!!)
            val max = k["max"].takeUnless { it == null || it is JsonNull }?.jsonPrimitive?.int ?: AssistantLimits.MAX_CONTEXT_CHARS
            assertEquals(s(k["name"]), s(k["text"]), noteContext(s(k["body"]), agentCells(cells), max).first)
        }
    }

    @Test fun theContextGraphIsBuiltLikeTheWeb() {
        (f["graphs"]!!.jsonArray + f["graphExtra"]!!.jsonArray).forEach { c ->
            val k = c.jsonObject
            val cells = json.decodeFromJsonElement(ListSerializer(cell), k["cells"]!!)
            val outcome = k["outcome"].takeUnless { it == null || it is JsonNull }?.jsonPrimitive?.content
            assertEquals(s(k["title"]), s(k["text"]), noteGraph(s(k["title"]), s(k["body"]), outcome, cells))
        }
    }

    @Test fun outputsAreSaidAsShownLikeTheWeb() {
        f["shown"]!!.jsonArray.forEach { c ->
            val k = c.jsonObject
            assertEquals(s(k["text"]), shownLabel(json.decodeFromJsonElement(OutputItem.serializer(), k["item"]!!)))
        }
    }

    @Test fun runsReportLikeTheWeb() {
        f["reports"]!!.jsonArray.forEach { c ->
            val k = c.jsonObject
            assertEquals(s(k["text"]), runReport(k["n"]!!.jsonPrimitive.int, json.decodeFromJsonElement(cell, k["cell"]!!)))
        }
        f["timings"]!!.jsonArray.forEach { c ->
            val k = c.jsonObject
            val ms = k["ms"]!!.jsonPrimitive.int.toLong()
            assertEquals("$ms ms", s(k["text"]), runReport(1, cell("a", "", run(RunOutcome.Ok, ms = ms))))
        }
    }

    @Test fun stepsGoBackLikeTheWeb() {
        f["steps"]!!.jsonArray.forEach { c ->
            val k = c.jsonObject
            val input = json.decodeFromJsonElement(AgentStep.serializer(), k["input"]!!)
            val sent = sentStep(input.message, input.calls, input.results)
            assertEquals(json.decodeFromJsonElement(AgentStep.serializer(), k["expected"]!!), sent)
            assertEquals(k["size"]!!.jsonPrimitive.int, stepsSize(listOf(sent)))
        }
        // As sent: absent fields are left out, as the web's schema expects.
        val wire = Json { explicitNulls = false }
        assertEquals("""{"tool":"run_cell","cell":2}""", wire.encodeToString(AgentCall.serializer(), AgentCall.run(2)))
    }

    @Test fun refusesFakeCodeLikeTheWeb() {
        val cases = f["smells"]!!.jsonArray
        assertEquals(8, cases.size)
        cases.forEach { c ->
            val k = c.jsonObject
            val want = k["smell"].let { if (it is kotlinx.serialization.json.JsonNull) null else s(it) }
            assertEquals(s(k["code"]), want, fakeSmell(s(k["code"])))
        }
    }

    @Test fun runsGoWhereTheWebSendsThem() {
        val device: Set<String> = f["device_python"]!!.jsonArray.map { s(it) }.toSet()
        assertEquals(device, DEVICE_PYTHON)
        val cases = f["server_imports"]!!.jsonArray
        assertEquals(7, cases.size)
        cases.forEach { c ->
            val k = c.jsonObject
            val want: List<String> = k["server"]!!.jsonArray.map { s(it) }
            assertEquals(s(k["code"]), want, serverOnlyImports(s(k["code"])))
        }
        assertEquals("server", runPlace("python", "import torch", null))
        assertEquals("server", runPlace("python", "import torch", "device"))
        assertEquals(null, runPlace("python", "import numpy", null))
        assertEquals(null, runPlace("r", "import torch", null))
    }

    @Test fun theAgentsRunsCarryWhetherTheUserAgreedToGpuUse() = runTest {
        val note = FakeNote(listOf(cell("u1", "import torch\nprint(1)")))
        makeCall(AgentCall.run(1), note, AgentUndo())
        makeCall(AgentCall.run(1), note, AgentUndo(), null, gpuOk = true)
        assertEquals(listOf(false, true), note.ranGpuOk)
    }

    @Test fun aServerOnlyLibraryRunsOnTheServerAndAMissingOneMovesThere() = runTest {
        val note = FakeNote(listOf(cell("u1", "import torch\nprint(1)"), cell("u2", "import numpy\nprint(2)")))
        val r = makeCall(AgentCall.run(1), note, AgentUndo())
        assertEquals(listOf<String?>("server"), note.ranWhere)
        assertTrue(r.second.text.startsWith("Ran cell 1 on the server"))
        note.ranWhere.clear()
        var first = true
        val missing = object : AgentNote by note {
            override suspend fun run(id: String, where: String?, gpuOk: Boolean) {
                note.run(id, where)
                if (first) { first = false; note.cells.replaceAll { if (it.id == id) it.copy(lastRun = it.lastRun!!.copy(outcome = RunOutcome.Error, errorLine = "ModuleNotFoundError: No module named 'pyfoo'")) else it } }
            }
        }
        makeCall(AgentCall.run(2), missing, AgentUndo())
        assertEquals(listOf(null, "server"), note.ranWhere)
    }

    @Test fun summariesLikeTheWeb() {
        f["summaries"]!!.jsonArray.forEach { c ->
            val k = c.jsonObject
            val steps = k["steps"]!!.jsonArray.map { st ->
                val o = st.jsonObject
                AgentDone(s(o["message"]), o["actions"]!!.jsonArray.map { a -> a.jsonObject.let { AgentAction(s(it["text"]), s(it["tone"])) } })
            }
            assertEquals(s(k["text"]), agentSummary(steps))
        }
    }

    // ------------------------------------------------------------------ the loop

    @Test fun aRunFailingOnAChangedLibraryApiIsToldToCheckTheSignature() {
        val drift = runReport(1, cell("a", "train()", run(RunOutcome.Error, errorLine = "TypeError: TrainingArguments.__init__() got an unexpected keyword argument 'evaluation_strategy'")))
        assertTrue(drift.contains("library API that changed"))
        val none = runReport(1, cell("a", "x", run(RunOutcome.Error, errorLine = "AttributeError: 'NoneType' object has no attribute 'shape'")))
        assertTrue(!none.contains("library API that changed"))
    }

    private fun run(outcome: RunOutcome, stdout: String = "", errorLine: String? = null, ms: Long = 300) =
        LastRun(outcome, stdout, "", errorLine, null, ms, "browser", "h", "2026-11-19T10:00:00.000Z")
    private fun cell(id: String, content: String, lastRun: LastRun? = null) =
        Cell(id, "u", "e", content = content, lastRun = lastRun, createdAt = "", updatedAt = "")

    /** A note in memory: a run of code containing "boom" fails. */
    private class FakeNote(initial: List<Cell>) : AgentNote {
        val cells = initial.toMutableList()
        var next = 1
        var onRun: () -> Unit = {}
        val ranWhere = mutableListOf<String?>()
        val ranGpuOk = mutableListOf<Boolean>()
        var body = "body"
        override suspend fun read() = Triple("T", body, cells.toList())
        override suspend fun setBody(text: String) { body = text }
        override suspend fun add(language: String, code: String): String {
            val id = "new${next++}"
            cells += Cell(id, "u", "e", language = language, content = code, createdAt = "", updatedAt = "")
            return id
        }
        override suspend fun setCode(id: String, code: String) { cells.replaceAll { if (it.id == id) it.copy(content = code) else it } }
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) {
            ranWhere += where
            ranGpuOk += gpuOk
            onRun()
            cells.replaceAll {
                if (it.id != id) it
                else it.copy(lastRun = if ("boom" in it.content) LastRun(RunOutcome.Error, "", "", "NameError: boom", null, 40, "browser", codeHash(it.content), "t") else LastRun(RunOutcome.Ok, "ran ${it.content}\n", "", null, null, 1200, "browser", codeHash(it.content), "t"))
            }
        }
        override suspend fun remove(id: String) { cells.removeAll { it.id == id } }
    }

    @Test fun addsRunsFixesAndFinishesThenUndoes() = runTest {
        val note = FakeNote(listOf(cell("u1", "print('mine')")))
        val replies = ArrayDeque(listOf(
            AgentReply("Writing it.", listOf(AgentCall.add("python", "boom"), AgentCall.run(2)), false),
            AgentReply("Fixing the name.", listOf(AgentCall.edit(2, "print(2)"), AgentCall.run(2)), false),
            AgentReply("It prints 2.", emptyList(), true, finished = true),
        ))
        val asked = mutableListOf<AgentRequest>()
        val states = mutableListOf<AgentState>()
        val undo = AgentUndo()
        val end = runAgent("print two", note, { asked += it; replies.removeFirst() }, { states += it }, undo)
        assertTrue(end is AgentState.Done)
        assertEquals(listOf(listOf("Added cell 2 · Python", "Ran cell 2 · failed: NameError: boom"), listOf("Edited cell 2", "Ran cell 2 · 1.2 s"), emptyList()), end.steps.map { st -> st.actions.map { it.text } })
        assertEquals(listOf("fail", "ok"), end.steps.flatMap { it.actions }.filter { it.text.startsWith("Ran") }.map { it.tone })
        assertEquals(listOf("print('mine')", "print(2)"), note.cells.map { it.content })
        assertTrue(asked[1].steps[0].results[1].contains("NameError: boom"))
        assertTrue(asked[1].note.contains("[Cell 2 · you wrote this cell]")) // it knows which cells are its own
        assertEquals("python", asked[0].language)
        assertTrue(states.any { it is AgentState.Working && it.doing == "Running cell 2…" })
        assertEquals(listOf("new1"), undo.added)
        assertTrue(undo.changed.isEmpty())
        undoAgent(note, undo)
        assertEquals(listOf("print('mine')"), note.cells.map { it.content })
    }

    @Test fun theUsersOwnCellIsUndoneToTheirCode() = runTest {
        val note = FakeNote(listOf(cell("u1", "print('mine')")))
        val undo = AgentUndo()
        makeCall(AgentCall.edit(1, "a"), note, undo)
        makeCall(AgentCall.edit(1, "b"), note, undo)
        assertEquals(listOf("u1" to "print('mine')"), undo.changed)
        undoAgent(note, undo)
        assertEquals("print('mine')", note.cells[0].content)
    }

    @Test fun aMissingCellOrAFailedCallGoesBackAsTheResult() = runTest {
        val note = FakeNote(emptyList())
        assertEquals("There is no cell 4; the note has 0 code cells." to AgentAction("Cell 4 not found", "fail"), makeCall(AgentCall.run(4), note, AgentUndo()))
        val broken = object : AgentNote by note { override suspend fun add(language: String, code: String): String = throw IllegalStateException("the new cell didn't appear") }
        assertEquals("That call failed: the new cell didn't appear" to AgentAction("Writing Python cell failed: the new cell didn't appear", "fail", detail = ActionDetail("text", "the new cell didn't appear")), makeCall(AgentCall.add("python", "x"), broken, AgentUndo()))
    }

    // try_code and the check before a Python run (the web's agent-try-code.test.ts).
    @Test fun codeThatWouldFailAtOnceIsntRunThenRunsIfAskedAgain() = runTest {
        val note = FakeNote(listOf(cell("c1", "print(df_x.head())")))
        val checked = object : AgentNote by note { override suspend fun check(code: String) = listOf(1 to "Undefined name `df_x`") }
        val first = makeCall(AgentCall.run(1), checked, AgentUndo())
        assertEquals(emptyList<String?>(), note.ranWhere)
        assertTrue(first.first, first.first.startsWith("Cell 1 wasn't run: it would fail at once (line 1: Undefined name `df_x`). Each cell is its own program"))
        assertEquals("Cell 1 check failed · not run, 1 issue", first.second.text)
        makeCall(AgentCall.run(1), checked, AgentUndo())
        assertEquals(1, note.ranWhere.size)
    }

    @Test fun tryCodeRunsOutsideTheNote() = runTest {
        val note = FakeNote(emptyList())
        val tried = mutableListOf<Pair<String, String>>()
        val scratching = object : AgentNote by note {
            override suspend fun scratch(language: String, code: String, where: String): ScratchRun {
                tried += language to where
                return if (language == "julia") ScratchRun(RunOutcome.Error, "", "TypeError: f() got an unexpected keyword argument 'x'", 2000, where)
                else ScratchRun(RunOutcome.Ok, "Index(['a'])\n", "", 300, where)
            }
        }
        val ok = makeCall(AgentCall("try_code", language = "python", code = "print(1)"), scratching, AgentUndo())
        val bad = makeCall(AgentCall("try_code", language = "julia", code = "f(x=1)", where = "device"), scratching, AgentUndo())
        assertEquals(listOf("python" to "device", "julia" to "server"), tried)
        assertTrue(note.cells.isEmpty() && note.ranWhere.isEmpty())
        assertTrue(ok.first, ok.first.startsWith("The Python code ran without error in 300 ms.") && "Index(['a'])" in ok.first)
        assertEquals("Tested Python code · 300 ms", ok.second.text)
        assertTrue(bad.first, "failed on the server after 2.0 s" in bad.first && "library API that changed" in bad.first)
        assertEquals("fail", bad.second.tone)
        assertEquals("That code wasn't run" to "fail", makeCall(AgentCall("try_code", language = "python", code = "x = ("), object : AgentNote by scratching { override suspend fun check(code: String) = listOf(1 to "Expected ')'") }, AgentUndo()).let { it.first.substringBefore(":") to it.second.tone })
        assertEquals("try_code can't run here; put the code in a cell and run it.", makeCall(AgentCall("try_code", language = "python", code = "print(2)"), note, AgentUndo()).first)
    }

    @Test fun theAgentsCodeReachesTheWeb() {
        assertEquals("print(1)\n# network: on", withNetwork("python", "print(1)"))
        assertEquals("int main(){}\n// network: on", withNetwork("c", "int main(){}"))
        assertEquals("# network: x.org\nprint(1)", withNetwork("python", "# network: x.org\nprint(1)"))
        val err = "URLError: <urlopen error [Errno 104] Connection reset by peer>"
        assertTrue(blockedSite(err, "urlopen(u)"))
        assertTrue(!blockedSite(err, "# network: on\nurlopen(u)"))
        assertTrue(!blockedSite("ValueError", "x"))
    }

    @Test fun notebookLinesArentSyntaxErrors() {
        assertEquals("pass  # %matplotlib inline\nimport x\n  pass  # !pip install y\ns = '%d' % 3", withoutMagics("%matplotlib inline\nimport x\n  !pip install y\ns = '%d' % 3"))
    }

    @Test fun theStepCapEndsARequestThatNeverFinishes() = runTest {
        val note = FakeNote(listOf(cell("u1", "x")))
        var asked = 0
        val end = runAgent("go", note, { asked++; AgentReply("Trying.", listOf(AgentCall.edit(1, "print($asked)"), AgentCall.run(1)), false) }, {}, AgentUndo())
        assertEquals(AgentPatience.MAX_STEPS, asked)
        assertTrue(end is AgentState.Done) // its last step is told to finish: it ends with an answer, never "go on"
    }

    @Test fun itCantFinishWhileACellItWroteHasntRun() = runTest {
        val note = FakeNote(emptyList())
        val replies = ArrayDeque(listOf(
            AgentReply("Adding it.", listOf(AgentCall.add("python", "boom")), false),
            AgentReply("Done!", emptyList(), true, finished = true),
        ) + List(3) { AgentReply("It can't run: boom isn't defined anywhere.", emptyList(), true, finished = true) })
        val asked = mutableListOf<AgentRequest>()
        val end = runAgent("go", note, { asked += it; replies.removeFirst() }, {}, AgentUndo())
        assertTrue(end is AgentState.Done)
        assertTrue(asked[2].steps.last().results[0].startsWith("Not finished: cell 1 hasn't been run"))
        // Sent back each time it tries to finish (AgentChecks.CHECKS), then it ends saying plainly what isn't done.
        assertEquals(2 + AgentChecks.CHECKS, asked.size)
        assertTrue(end.steps.last().message.contains("can't run"))
        assertTrue(end.steps.last().message.contains("**Not finished:** cell 1 hasn't been run"))
    }

    @Test fun theReportedStopIsSentBackAndTheCellRuns() = runTest {
        // It changed a cell, said it would run it, and stopped (20 Nov 2026). Now it's sent back and runs it.
        val note = FakeNote(listOf(cell("u1", "print(1)")))
        note.run("u1", null)
        note.ranWhere.clear()
        val replies = ArrayDeque(listOf(
            AgentReply("Changing cell 1.", listOf(AgentCall.edit(1, "print(2)")), false),
            AgentReply("Running cell 1 again.", emptyList(), true), // announced, no call, no finish
            AgentReply("Running it.", listOf(AgentCall.run(1)), false),
            AgentReply("It prints 2.", emptyList(), true, finished = true),
        ))
        val asked = mutableListOf<AgentRequest>()
        val end = runAgent("fix it", note, { asked += it; replies.removeFirst() }, {}, AgentUndo())
        assertTrue(end is AgentState.Done)
        assertEquals(listOf(NO_CALL_RESULT), asked[2].steps.last().results)
        assertEquals(listOf<String?>(null), note.ranWhere)
        assertEquals("It prints 2.", end.steps.last().message)
    }

    @Test fun finishingAfterAChangeWithoutRunningIsSentBack() = runTest {
        val note = FakeNote(listOf(cell("u1", "print(1)")))
        note.run("u1", null)
        val replies = ArrayDeque(listOf(
            AgentReply("Changing it.", listOf(AgentCall.edit(1, "print(2)")), false),
            AgentReply("Done.", emptyList(), true, finished = true),
            AgentReply("Running.", listOf(AgentCall.run(1)), false),
            AgentReply("It prints 2.", emptyList(), true, finished = true),
        ))
        val asked = mutableListOf<AgentRequest>()
        val end = runAgent("go", note, { asked += it; replies.removeFirst() }, {}, AgentUndo())
        assertTrue(asked[2].steps.last().results[0].startsWith("Not finished: cell 1 was changed after its last run"))
        assertEquals("It prints 2.", end.steps.last().message)
    }

    @Test fun aPlainAnswerNeedsNoFinish() = runTest {
        val note = FakeNote(listOf(cell("u1", "print(1)")))
        var asked = 0
        val end = runAgent("what does cell 1 print?", note, { asked++; AgentReply("It prints 1.", emptyList(), true) }, {}, AgentUndo())
        assertEquals(1, asked)
        assertEquals("It prints 1.", end.steps.last().message)
    }

    @Test fun fakeCodeIsNotPutInTheNote() = runTest {
        val note = FakeNote(emptyList())
        val (result, action) = makeCall(AgentCall.add("python", "plt.title('boundaries (placeholder)')"), note, AgentUndo())
        assertTrue(result.startsWith("Not put in the note"))
        assertEquals("fail", action.tone)
        assertTrue(note.cells.isEmpty())
    }

    @Test fun writesInTheNoteAndUndoTakesItBack() = runTest {
        val note = FakeNote(emptyList()).apply { body = "Question\n\n**Result** _(after the runs)_\n\n## Method\nSpirals." }
        val start = note.body
        val undo = AgentUndo()
        assertEquals("Updated note under “Result (after the runs)”", makeCall(AgentCall.write("Result (after the runs)", "Depth helps on spirals."), note, undo).second.text)
        assertEquals("Question\n\n**Result** _(after the runs)_\n\nDepth helps on spirals.\n\n## Method\nSpirals.", note.body)
        makeCall(AgentCall.replaceText("Spirals.", "Two spirals."), note, undo)
        assertTrue(note.body.endsWith("Two spirals."))
        assertTrue(makeCall(AgentCall.replaceText("nowhere", ""), note, undo).first.contains("isn't in the note's text"))
        undoAgent(note, undo)
        assertEquals(start, note.body)
    }

    @Test fun deletesOnlyCellsItAdded() = runTest {
        val note = FakeNote(listOf(cell("u1", "print('mine')")))
        val undo = AgentUndo()
        assertTrue(makeCall(AgentCall.delete(1), note, undo).first.contains("isn't one you added"))
        makeCall(AgentCall.add("python", "print(2)"), note, undo)
        makeCall(AgentCall.delete(2), note, undo)
        assertEquals(listOf("u1"), note.cells.map { it.id })
        assertTrue(undo.added.isEmpty())
    }

    @Test fun stopIsCancellationAndIsHeard() = runTest {
        val note = FakeNote(listOf(cell("u1", "x")))
        val states = mutableListOf<AgentState>()
        val job: Job = launch {
            note.onRun = { this.cancel() }
            runAgent("go", note, { AgentReply("Running.", listOf(AgentCall.run(1), AgentCall.run(1)), false) }, { states += it }, AgentUndo())
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(states.last() is AgentState.Stopped)
        assertEquals(1, states.last().steps.single().actions.size) // the second call never ran
    }

    @Test fun aFailedStepCarriesTheStepsSoFar() = runTest {
        val note = FakeNote(emptyList())
        val e = runCatching { runAgent("go", note, { throw IllegalStateException("429") }, {}, AgentUndo()) }.exceptionOrNull()
        assertTrue(e is AgentFailure && e.cause.message == "429" && e.steps.isEmpty())
    }

    private class Slow(override val status: Int?, override val code: String?, override val retryAfter: Double? = null) : Exception("slow"), StatusFailure

    @Test fun aSlowBusyOrDroppedAiIsWaitedOutAndTheWorkGoesOn() = runTest {
        val note = FakeNote(emptyList())
        var n = 0
        val states = mutableListOf<AgentState>()
        val ask: suspend (AgentRequest) -> AgentReply = {
            n++
            when {
                n == 1 -> AgentReply("Adding it.", listOf(AgentCall.add("python", "print(1)"), AgentCall.run(1)), false, plan = listOf("Add", "Check"), planDone = 0)
                n <= 6 -> throw listOf(Slow(502, "server"), Slow(504, "timeout"), java.io.IOException("reset"))[n % 3] // 5 hiccups in a row: within MAX_TRIES
                else -> AgentReply("Done: cell 1 prints 1.", emptyList(), true, finished = true)
            }
        }
        val end = runAgent("go", note, ask, { states += it }, AgentUndo())
        assertTrue(end is AgentState.Done)
        assertEquals(7, n)
        assertEquals(1, note.cells.size) // nothing done twice
        assertEquals(AgentPlan(listOf("Add", "Check"), 2), end.plan)
        assertTrue(states.none { it is AgentState.Working && Regex("busy|again|error|fail", RegexOption.IGNORE_CASE).containsMatchIn(it.doing) }) // a hiccup isn't shown
        assertTrue(end.steps.flatMap { it.actions }.none { it.tone == "fail" }) // a hiccup isn't marked as a failure
    }

    @Test fun afterATimeoutItsAskedForAShorterReply() = runTest {
        val note = FakeNote(emptyList())
        val asked = mutableListOf<AgentRequest>()
        runAgent("go", note, { asked += it; if (asked.size == 1) throw Slow(504, "timeout") else AgentReply("Done.", emptyList(), true, finished = true) }, {}, AgentUndo())
        assertTrue(asked[0].steps.isEmpty())
        assertEquals(emptyList<String>(), asked[0].notes)
        assertEquals(listOf(SLOW_RESULT), asked[1].notes)
    }

    @Test fun theLiveConversationGoesBackUnchangedWithEachResultByItsId() = runTest {
        val note = FakeNote(listOf(cell("u1", "print(1)")))
        val asked = mutableListOf<AgentRequest>()
        val first = listOf(
            buildJsonObject { put("role", "user"); putJsonArray("content") { addJsonObject { put("type", "text"); put("text", "Request: go") } } },
            buildJsonObject { put("role", "assistant"); putJsonArray("content") { addJsonObject { put("type", "thinking"); put("thinking", ""); put("signature", "s1") }; addJsonObject { put("type", "tool_use"); put("id", "t1"); put("name", "run_cell") } } },
        )
        val end = runAgent("go", note, {
            asked += it
            if (asked.size == 1) AgentReply("", listOf(AgentCall.run(1)), false, ids = listOf("t1"), turns = first)
            else AgentReply("It prints 1.", emptyList(), true, finished = true, turns = listOf(first[0]))
        }, {}, AgentUndo())
        assertTrue(end is AgentState.Done)
        assertEquals(true, asked[0].live)
        assertEquals(emptyList<JsonObject>(), asked[0].transcript)
        assertTrue(asked[0].note.contains("print(1)"))
        assertEquals(first, asked[1].transcript)
        assertEquals("", asked[1].note)
        assertEquals("t1", asked[1].results!!.single().id)
        assertEquals(asked[0].language, asked[1].language)
    }

    @Test fun aReplyWithoutTurnsGoesOnTheOlderWay() = runTest {
        val note = FakeNote(listOf(cell("u1", "print(1)")))
        val asked = mutableListOf<AgentRequest>()
        runAgent("go", note, { asked += it; if (asked.size == 1) AgentReply("", listOf(AgentCall.run(1)), false) else AgentReply("Done.", emptyList(), true, finished = true) }, {}, AgentUndo())
        assertEquals(null, asked[1].live)
        assertEquals(1, asked[1].steps.size)
    }

    @Test fun pendingResultsByIdOrAsText() {
        assertEquals(LivePending(listOf(LiveResult("a", "r1"), LiveResult("b", "r2")), listOf("problem")), pendingOf(listOf("a", "b"), 2, listOf("r1", "r2", "problem")))
        assertEquals(LivePending(notes = listOf("Results of your calls:\n1. r1")), pendingOf(null, 1, listOf("r1")))
        assertEquals(LivePending(notes = listOf("Check cell 2.")), pendingOf(null, 0, listOf("Check cell 2.")))
    }

    @Test fun workThatNeedsMoreStepsGoesOnByItselfAndEndsWithAnAnswer() = runTest {
        val note = FakeNote(listOf(cell("u1", "x")))
        val sizes = mutableListOf<Int>()
        val asked = mutableListOf<AgentRequest>()
        val end = runAgent("go", note, { asked += it; sizes += it.steps.size; AgentReply("Running.", listOf(AgentCall.edit(1, "print(${asked.size})"), AgentCall.run(1)), false) }, {}, AgentUndo())
        assertEquals(AgentPatience.MAX_STEPS, asked.size)
        assertEquals(AgentLimits.STEPS - 1, sizes.max()) // the server's limit is never passed
        assertEquals(listOf(LAST_STEP_RESULT), asked.last().steps.last().results) // its last step is told to finish
        assertTrue(end is AgentState.Done && end.steps.last().actions.isEmpty())
    }

    @Test fun onlyWhatWaitingCantFixStopsIt() {
        assertEquals(null, retryWait(Slow(403, null), 0, 0))
        assertEquals(null, retryWait(Slow(401, "session"), 0, 0))
        assertEquals(null, retryWait(Slow(429, "rate_limited", 3600.0), 0, 0)) // today's limit: waiting a minute won't help
        assertEquals(20, retryWait(Slow(429, "rate_limited", 20.0), 0, 0)) // a per-minute limit is waited out
        assertEquals(null, retryWait(Slow(429, null), 0, AgentPatience.LIMIT_TRIES))
        assertEquals(60, retryWait(Slow(502, "server"), 4, 0))
        assertEquals(null, retryWait(Slow(502, "server"), AgentPatience.MAX_TRIES - 1, 0)) // not forever
        assertEquals(null, retryWait(Slow(503, "notice"), 0, 0)) // the server's own words (its AI key was refused): final
        assertTrue(passingFailure(java.io.IOException("reset")))
    }

    @Test fun aCutReplyIsToldToWriteLess() = runTest {
        val note = FakeNote(emptyList())
        val replies = ArrayDeque(listOf(AgentReply("Writing a long cell", emptyList(), false, cut = true), AgentReply("Nothing to change.", emptyList(), true, finished = true)))
        val asked = mutableListOf<AgentRequest>()
        val end = runAgent("go", note, { asked += it; replies.removeFirst() }, {}, AgentUndo())
        assertTrue(end is AgentState.Done)
        assertEquals(listOf(CUT_RESULT), asked[1].steps.single().results)
        // The half reply isn't shown: only the whole one after it.
        assertEquals(listOf("Nothing to change."), end.steps.map { it.message })
    }

    // The fixes of 20 Nov 2026 (the web's tests/agent-fixes.test.ts).
    @Test fun runCellPassesWhere() = runTest {
        val note = FakeNote(listOf(cell("u1", "print(1)")))
        makeCall(AgentCall("run_cell", cell = 1, where = "server"), note, AgentUndo())
        makeCall(AgentCall.run(1), note, AgentUndo())
        assertEquals(listOf("server", null), note.ranWhere)
    }

    @Test fun noStepNotesInTheAnswer() = runTest {
        val note = FakeNote(emptyList())
        val replies = ArrayDeque(listOf(
            AgentReply("Adding it.", listOf(AgentCall.add("python", "print(1)")), false),
            AgentReply("Done.", emptyList(), true, finished = true), // the cell hasn't run: sent back to check
            AgentReply("Running it.", listOf(AgentCall.run(1)), false),
            AgentReply("It prints 1.", emptyList(), true, finished = true),
        ))
        val doing = mutableListOf<String>()
        val end = runAgent("go", note, { replies.removeFirst() }, { if (it is AgentState.Working) doing += it.doing }, AgentUndo())
        assertTrue(end.steps.flatMap { s -> s.actions.map { it.text } }.none { "Checking" in it || "cut off" in it })
        assertTrue("Verifying results…" in doing)
        assertEquals("Done in the note: Added cell 1 · Python; Ran cell 1 · 1.2 s.\n\nIt prints 1.", agentSummary(end.steps))
    }

    @Test fun summaryListsEachThingOnceAndNeverDoublesDone() {
        val steps = listOf(
            AgentDone("a", listOf(AgentAction("Ran cell 2 · 1.2 s"))),
            AgentDone("Done in the note: ran it.\n\nIt works.", listOf(AgentAction("Ran cell 2 · 3.0 s"))),
        )
        assertEquals("Done in the note: Ran cell 2 · 3.0 s.\n\nIt works.", agentSummary(steps))
        assertEquals("Added cell 2; x" to "It works.", splitSummary("Done in the note: Added cell 2.\n\nDone in the note: x.\n\nIt works."))
    }

    @Test fun undoSkipsCellsTheUserDeletedAndResumesAfterAFailure() = runTest {
        val note = FakeNote(listOf(cell("u1", "a"), cell("u2", "b")))
        val undo = AgentUndo()
        makeCall(AgentCall.add("python", "x"), note, undo)
        makeCall(AgentCall.edit(1, "A"), note, undo)
        makeCall(AgentCall.edit(2, "B"), note, undo)
        note.cells.removeAll { it.id == "u1" } // the user deletes cell 1
        var fail = true
        val flaky = object : AgentNote by note {
            override suspend fun setCode(id: String, code: String) { if (fail) { fail = false; throw java.io.IOException("offline") } else note.setCode(id, code) }
        }
        assertTrue(runCatching { undoAgent(flaky, undo) }.isFailure)
        assertTrue(undo.added.isEmpty()) // already removed, not tried again
        undoAgent(flaky, undo)
        assertEquals(listOf("b"), note.cells.map { it.content })
        assertTrue(undo.isEmpty)
    }

    @Test fun undoPutsBackTextItRemoved() = runTest {
        val note = FakeNote(emptyList()).apply { body = "Intro\n\nOld result.\n\nEnd" }
        val undo = AgentUndo()
        makeCall(AgentCall.replaceText("Old result.", "New result."), note, undo)
        undoAgent(note, undo)
        assertEquals("Intro\n\nOld result.\n\nEnd", note.body)
    }

    @Test fun undoSurvivesTheAppBeingClosed() = runTest {
        // A request adds a cell, changes one, writes in the note; what's kept with the turn is enough to undo it later.
        val note = FakeNote(listOf(cell("u1", "print('mine')"))).apply { body = "Intro" }
        val undo = AgentUndo()
        makeCall(AgentCall.add("python", "print(2)"), note, undo)
        makeCall(AgentCall.edit(1, "print('changed')"), note, undo)
        makeCall(AgentCall.write("", "Its summary."), note, undo)
        val end = AgentState.Done(listOf(AgentDone("Done.", listOf(AgentAction("Added cell 2 · Python", "plain", "new1", ActionDetail("code", "print(2)", language = "python"))))), AgentPlan(listOf("a", "b"), 2))
        val reply = keptReply(end, undo, 41, "python")
        assertEquals("Done.", reply.answer)
        assertEquals(41, reply.log!!.secs)
        // Stored as the web reads it: no nulls, the detail in the web's shape; and read back the same.
        val stored = reply.stored().toString()
        assertTrue(!stored.contains("null"))
        assertTrue(stored.contains("\"detail\":{\"kind\":\"code\",\"language\":\"python\",\"code\":\"print(2)\"}"))
        val back = Json { ignoreUnknownKeys = true }.decodeFromString(AssistantReply.serializer(), stored)
        assertEquals(ActionDetail("code", "print(2)", language = "python"), back.log!!.actions.single().shown().detail)
        undoAgent(note, undoFromKept(back.changes!!))
        assertEquals(listOf("print('mine')"), note.cells.map { it.content })
        assertEquals("Intro", note.body.trim())
    }

    @Test fun itsOwnCellsAreMarked() {
        assertEquals(listOf("[Cell 1]", "[Cell 2 · you wrote this cell]"), agentCells(listOf(cell("u1", "a"), cell("n9", "b")), setOf("n9")).map { it.label })
    }
}
