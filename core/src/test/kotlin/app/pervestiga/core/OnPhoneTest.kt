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

/** Notes that aren't synced: the phone's own, with an account or without. Nothing about them is sent, and signing in or out never takes them. */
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

    @Test fun withoutTheAccountsTheyAreWhole() {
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

    @Test fun aNoteMadeWithAnAccountIsThePhonesUnlessAllSync() {
        assertTrue(account.apply(Op.CreateNote(note("x", owner = "u")), t1, here = !account.all).onPhone("x"))
        val all = account.withPhone(alone).allToAccount()
        assertEquals(emptySet<String>(), all.phone)
        assertEquals(setOf("n", "sub"), all.outbox.mapNotNull { (it as? Op.CreateNote)?.note?.id }.toSet())
        assertEquals(1, all.outbox.count { it is Op.CreateProject })
        // Whichever went first, the one under the other is under it in the account too.
        val under = all.outbox.any { it is Op.CreateNote && it.note.id == "sub" && it.note.parentId == "n" } || all.outbox.any { it == Op.PatchNote("sub", fields("parent_id" to "n")) }
        assertTrue(under)
        assertFalse(all.apply(Op.CreateNote(note("x", owner = "u")), t1, here = !all.all).onPhone("x"))
    }

    @Test fun theAssistantsMemoryIsWhereItsNoteIs() {
        val made = account.withPhone(alone)
            .apply(Op.CreateNote(note("ma", MEMORY_TITLE, parent = "a")), t1, here = true)
            .apply(Op.CreateNote(note("mn", MEMORY_TITLE, parent = "n")), t1, here = true)
        assertFalse(made.onPhone("ma"))
        assertTrue(made.onPhone("mn"))
        assertFalse(made.toAccount("n").onPhone("mn"))
        assertTrue(made.toPhone("a", false, t1).onPhone("ma"))
    }

    @Test fun aNoteThatNoLongerSyncsStaysAndItsCopyIsLeftAlone() {
        val d = account.withPhone(alone).apply(Op.PatchNote("a", fields("title" to "Unsent")), t1).toPhone("a", false, t1)
        assertTrue(d.onPhone("a"))
        assertEquals("Unsent", d.notes["a"]!!.title)
        assertEquals(emptyList<Op>(), d.outbox) // from here on nothing of it goes
        assertEquals(mapOf("a" to t0), d.apart)
        // What happens to the copy is nothing to this phone.
        val later = listOf(note("a", "Elsewhere", owner = "u", at = "2026-12-24T12:00:00Z"))
        assertEquals("Unsent", d.withServerAccount(later, listOf(cell("other", "a")), emptyList(), t1).notes["a"]!!.title)
        assertEquals(setOf("ac"), d.withServerChanges(Changes(t1, notes = later, cells = listOf(cell("other", "a")), deleted = listOf(Changes.Deleted("cell", "ac"))), emptyList()).cellsOf("a").map { it.id }.toSet())
        assertEquals("Unsent", d.withServerChanges(Changes(t1, deleted = listOf(Changes.Deleted("note", "a"))), emptyList()).notes["a"]!!.title)
        // Nor does it come back when the note is deleted here, or after signing out and in again.
        val gone = d.apply(Op.DeleteNote("a"), t1)
        assertEquals(emptyList<Op>(), gone.outbox)
        assertFalse("a" in gone.withServerAccount(later, emptyList(), emptyList(), t1).notes)
        val again = LocalData().withServerAccount(later, emptyList(), emptyList(), t1)
        assertEquals("Unsent", again.withPhone(d.phoneOnly()).notes["a"]!!.title)
        assertFalse("a" in again.withPhone(gone.phoneOnly()).notes)
        // Until it is wanted here again.
        assertEquals("Elsewhere", gone.wanted("a").withServerAccount(later, emptyList(), emptyList(), t1).notes["a"]!!.title)
    }

    @Test fun itsCopyIsDeletedOnlyWhenAsked() {
        val d = account.toPhone("a", true, t1)
        assertEquals(listOf(Op.PatchNote("a", fields("deleted_at" to t1))), d.outbox)
        assertNull(d.notes["a"]!!.deletedAt)
        // One the account never had leaves nothing there.
        val new = account.apply(Op.CreateNote(note("x", owner = "u")), t1).apply(Op.CreateCells(listOf(cell("xc", "x"))), t1).toPhone("x", true, t1)
        assertEquals(emptyList<Op>(), new.outbox)
        assertEquals(emptyMap<String, String>(), new.apart)
        assertEquals(1, new.toAccount("x").outbox.count { it is Op.CreateNote })
    }

    @Test fun aNoteThatComesBackIsComparedWithItsCopy() {
        val d = account.toPhone("a", false, t1).apply(Op.PatchNote("a", fields("title" to "Here")), t1).toAccount("a")
        assertEquals(listOf(Op.JoinNote("a", t0)), d.outbox)
        assertFalse(d.onPhone("a"))
        assertEquals("Here", d.withServerChanges(Changes(t1, notes = listOf(note("a", "There", owner = "u", at = t1))), emptyList()).notes["a"]!!.title)
        val c = cell("ac", "a")
        assertFalse(d.otherVersion("a", note("a", "Old", at = t0), listOf(c), t0)) // as it was left
        assertTrue(d.otherVersion("a", note("a", "There", at = "2026-12-24T10:00:01+00:00"), listOf(c), t0))
        assertTrue(d.otherVersion("a", note("a", at = t0), listOf(c.copy(content = "x", updatedAt = t1)), t0))
        assertFalse(d.otherVersion("a", note("a", "Here", at = t1), listOf(c.copy(updatedAt = t1)), t0)) // sent before, and cut off
        // Off again before it was sent: the time its copy was last known is still the first.
        assertEquals(mapOf("a" to t0), d.copy(syncedAt = t1).toPhone("a", false, t1).apart)
    }

    @Test fun theAccountsPartIsWhatIsNotThePhones() {
        val d = account.withPhone(alone).apply(Op.PatchNote("a", fields("title" to "Unsent")), t1)
        val left = d.accountOnly()
        assertEquals(LocalData(outbox = d.outbox), left) // read as a whole the next time
    }

    @Test fun everythingStaysWhenItsOwnerSignsOut() {
        val synced = account.withPhone(alone).apply(Op.PatchNote("a", fields("title" to "Unsent")), t1)
            .apply(Op.CreateProject(Project("new", "New")), t1).apply(Op.CreateNote(note("x", project = "new", owner = "u")), t1)
            .apply(Op.DeleteCell("ac"), t1)
        val out = synced.staying(t1)
        val here = out.phoneOnly()
        assertEquals(synced.notes, here.notes)
        assertEquals(synced.cells, here.cells)
        assertEquals(synced.projects, here.projects)
        assertEquals(here.notes.keys + here.projects.map { it.id }, here.phone)
        assertEquals(emptyList<Op>(), here.outbox)
        // Only what isn't about a note or project that is here still waits.
        assertTrue(out.accountOnly().outbox.all { it is Op.DeleteCell })
        // Written while signed out, and signed in again: each joins, the phone's own don't.
        val wrote = here.apply(Op.PatchNote("a", fields("title" to "Later")), t1, here = true)
        val back = out.accountOnly().withPhone(wrote).joinAgain(listOf("a", "ap", "x", "new", "gone"))
        assertEquals(alone.phone, back.phone)
        assertEquals(emptyMap<String, String>(), back.apart)
        assertTrue(Op.JoinNote("a", t0) in back.outbox)
        assertEquals(1, back.outbox.count { it is Op.CreateNote && it.note.id == "x" })
        assertEquals(setOf("ap", "new"), back.outbox.filterIsInstance<Op.CreateProject>().map { it.project.id }.toSet())
        // The account's older version doesn't write over it before it is sent.
        val whole = back.withServerAccount(listOf(note("a", "Old", owner = "u"), note("b", owner = "u")), emptyList(), listOf(Project("ap", "Account")), t1)
        assertEquals("Later", whole.notes["a"]!!.title)
        assertEquals(setOf("a", "b", "x", "n", "sub"), whole.notes.keys)
        assertEquals(setOf("p", "ap", "new"), whole.projects.map { it.id }.toSet())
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
