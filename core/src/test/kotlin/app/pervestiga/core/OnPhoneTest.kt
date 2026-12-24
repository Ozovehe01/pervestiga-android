package app.pervestiga.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Notes made without an account: the phone's own. Nothing about them is sent, and signing in or out never takes them. */
class OnPhoneTest {
    private val t0 = "2026-12-24T10:00:00Z"
    private val t1 = "2026-12-24T11:00:00Z"
    private fun note(id: String, title: String = id, project: String? = null, parent: String? = null, owner: String = PHONE_OWNER, at: String = t0) =
        Note(id, owner, project, parent, title, "", null, at, at)
    private fun cell(id: String, note: String, code: String = "", run: LastRun? = null) = Cell(id, PHONE_OWNER, note, content = code, lastRun = run, createdAt = t0, updatedAt = t0)
    private fun fields(vararg kv: Pair<String, String?>) = JsonObject(kv.associate { (k, v) -> k to (v?.let(::JsonPrimitive) ?: JsonNull) })

    /** One project, a note in it with a cell, and a note under that one. */
    private val alone = LocalData()
        .apply(Op.CreateProject(Project("p", "Lab")), t0, here = true)
        .apply(Op.CreateNote(note("n", project = "p")), t0, here = true)
        .apply(Op.CreateCells(listOf(cell("c", "n", "print(1)"))), t0, here = true)
        .apply(Op.CreateNote(note("sub", parent = "n")), t0, here = true)
    /** An account's copy, as the server sent it. */
    private val account = LocalData().withServerAccount(listOf(note("a", owner = "u")), listOf(cell("ac", "a")), listOf(Project("ap", "Account")), t0)

    @Test fun nothingAboutThemIsQueued() {
        val d = alone
            .apply(Op.PatchNote("n", fields("title" to "Warmup")), t1)
            .apply(Op.PatchCell("c", fields("content" to "print(2)")), t1)
            .apply(Op.RenameProject("p", "Bench"), t1)
            .apply(Op.DeleteCell("c"), t1)
            .apply(Op.DeleteNote("sub"), t1)
        assertEquals("Warmup", d.notes["n"]!!.title)
        assertEquals("Bench", d.projects.single().name)
        assertEquals(emptyList<Op>(), d.outbox)
        assertEquals(setOf("p", "n"), d.phone)
        assertEquals(LocalData(), d.apply(Op.DeleteNote("n"), t1).apply(Op.DeleteProject("p"), t1))
    }

    @Test fun signingInKeepsThemBesideTheAccounts() {
        val d = account.withPhone(alone)
        assertEquals(setOf("a", "n", "sub"), d.notes.keys)
        assertEquals(listOf("Account", "Lab"), d.projects.map { it.name })
        assertTrue(d.onPhone("n") && d.cellOnPhone("c") && !d.onPhone("a"))
        assertEquals(emptyList<Op>(), d.outbox)
        // A sync, of what changed or of the whole account, leaves them as they are.
        val whole = d.withServerAccount(listOf(note("b", owner = "u")), emptyList(), emptyList(), t1)
        assertEquals(setOf("b", "n", "sub"), whole.notes.keys)
        assertEquals(setOf("c"), whole.cells.keys)
        assertEquals(listOf("Lab"), whole.projects.map { it.name })
        val part = d.withServerChanges(Changes(t1, deleted = listOf(Changes.Deleted("note", "a"))), emptyList())
        assertEquals(setOf("n", "sub"), part.notes.keys)
        assertEquals(setOf("c"), part.cells.keys)
        // Even if the server named one of them.
        assertEquals(d.notes["n"], d.withServerNote(note("n", "Not mine")).notes["n"])
        assertEquals(d.cellsOf("n"), d.withServerCells("n", emptyList()).cellsOf("n"))
    }

    @Test fun signingOutKeepsThemAndTakesTheAccounts() {
        val back = account.withPhone(alone).phoneOnly()
        assertEquals(alone, back)
        // Filed in one of the account's projects, or under one of its notes: neither is there any more.
        val filed = account.withPhone(alone).apply(Op.PatchNote("n", fields("project_id" to "ap", "parent_id" to "a")), t1).phoneOnly()
        assertNull(filed.notes["n"]!!.projectId)
        assertNull(filed.notes["n"]!!.parentId)
        assertEquals("n", filed.notes["sub"]!!.parentId)
    }

    @Test fun aNoteMadeUnderOneOrInItsProjectIsThePhonesToo() {
        val d = account.withPhone(alone)
        assertTrue(d.apply(Op.CreateNote(note("x", project = "p", owner = "u")), t1).onPhone("x"))
        assertTrue(d.apply(Op.CreateNote(note("x", parent = "n", owner = "u")), t1).onPhone("x"))
        val made = d.apply(Op.CreateNote(note("x", project = "ap", owner = "u")), t1)
        assertFalse(made.onPhone("x"))
        assertEquals(1, made.outbox.size)
    }

    @Test fun anAccountsNoteFiledInOneOfThePhonesProjectsBringsOnlyTheName() {
        val d = account.withPhone(alone).apply(Op.PatchNote("a", fields("project_id" to "p")), t1)
        assertEquals(listOf(Op.CreateProject(Project("p", "Lab")), Op.PatchNote("a", fields("project_id" to "p"))), d.outbox)
        assertFalse("p" in d.phone)
        assertTrue(d.onPhone("n"))
    }

    @Test fun anAccountsNotePutUnderOneOfThePhonesStaysThere() {
        val d = account.withPhone(alone).apply(Op.PatchNote("a", fields("parent_id" to "n")), t1)
        assertEquals("n", d.notes["a"]!!.parentId)
        assertEquals(emptyList<Op>(), d.outbox) // the server knows no such note
        val later = d.withServerChanges(Changes(t1, notes = listOf(note("a", "Edited elsewhere", owner = "u", at = "2026-12-24T12:00:00Z"))), listOf(Project("ap", "Account")))
        assertEquals("Edited elsewhere", later.notes["a"]!!.title)
        assertEquals("n", later.notes["a"]!!.parentId)
        assertEquals(1, d.apply(Op.PatchNote("a", fields("parent_id" to null)), t1).outbox.size)
    }

    @Test fun aNoteJoinsTheAccountOnlyWhenAsked() {
        val drew = LastRun(RunOutcome.Ok, "1\n", "", null, null, 40, "browser", "h", t0, outputs = SavedOutputs(dir = "$PHONE_OWNER/c/r"))
        val d = account.withPhone(alone)
            .apply(Op.PatchCell("c", JsonObject(mapOf("last_run" to Json.encodeToJsonElement(LastRun.serializer(), drew)))), t1)
            .apply(Op.PatchNote("n", fields("pinned_at" to t1)), t1)
        assertEquals(emptyList<Op>(), d.outbox)
        val joined = d.toAccount("n")
        assertEquals(listOf("project.create", "note.create", "cells.create", "note.patch"), joined.outbox.map { kind(it) })
        assertEquals(setOf("sub"), joined.phone)
        val sent = (joined.outbox[2] as Op.CreateCells).rows.single()
        assertEquals("1\n", sent.lastRun!!.stdout)
        assertNull(sent.lastRun!!.outputs) // files on the phone the account can't open
        // From then on it is one of the account's, and joining again does nothing.
        assertEquals(joined, joined.toAccount("n"))
        assertEquals(5, joined.apply(Op.PatchNote("n", fields("title" to "T")), t1).apply(Op.PatchCell("c", fields("content" to "2")), t1).outbox.size)
        // The one under it says nothing of a parent it doesn't have there until that one joins.
        assertNull((account.withPhone(alone).toAccount("sub").outbox.single() as Op.CreateNote).note.parentId)
        assertEquals("n", account.withPhone(alone).toAccount("sub").notes["sub"]!!.parentId)
    }
    private fun kind(op: Op) = Json.encodeToJsonElement(Op.serializer(), op).let { (it as JsonObject)["type"] as JsonPrimitive }.content

    @Test fun aNewAttemptIsMadeAsTheServerMakesIt() {
        var ids = 0
        val run = LastRun(RunOutcome.Ok, "1\n", "", null, null, 40, "browser", "h", t0)
        val from = alone.apply(Op.PatchNote("n", fields("title" to "Warmup", "notes" to "**Change:** old\n\nWhy", "outcome" to "failure")), t0)
            .apply(Op.PatchCell("c", JsonObject(mapOf("last_run" to Json.encodeToJsonElement(LastRun.serializer(), run)))), t0)
        val d = from.attempt("n", "twice the rate", t1) { "new${ids++}" }.fold(from) { a, op -> a.apply(op, t1, here = true) }
        val made = d.notes["new0"]!!
        assertEquals("Warmup (attempt 2)", made.title)
        assertEquals("**Change:** twice the rate\n\nWhy", made.notes)
        assertEquals(listOf("p", null, "n"), listOf(made.projectId, made.outcome, made.derivedFrom))
        assertEquals("print(1)", d.cellsOf("new0").single().content)
        assertNull(d.cellsOf("new0").single().lastRun)
        assertTrue(d.onPhone("new0"))
        val third = d.attempt("new0", "", t1) { "next${ids++}" }
        assertEquals("Warmup (attempt 3)", (third.first() as Op.CreateNote).note.title)
    }

    @Test fun aCopyKeptBeforeThisReadsAsTheAccounts() {
        val old = Json.decodeFromString(LocalData.serializer(), """{"notes":{},"projects":[{"id":"ap","name":"A"}],"syncedAt":"$t0"}""")
        assertEquals(emptySet<String>(), old.phone)
    }
}
