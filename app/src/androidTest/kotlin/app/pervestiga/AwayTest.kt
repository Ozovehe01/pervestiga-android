package app.pervestiga

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.AgentState
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.onPhone
import app.pervestiga.data.Backend
import app.pervestiga.data.Offline
import app.pervestiga.data.OpenedNote
import app.pervestiga.data.SessionKeeper
import app.pervestiga.run.AgentRuns
import app.pervestiga.run.AgentService
import app.pervestiga.run.CellRun
import app.pervestiga.run.CellRuns
import app.pervestiga.ui.AgentSessions
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** The Assistant going on with its note closed, on a real Android: no account and no AI, only the parts that keep it going. */
@RunWith(AndroidJUnit4::class)
class AwayTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun id() = UUID.randomUUID().toString()
    private fun <T> onMain(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(180_000) { withContext(Dispatchers.Main) { block() } } }
    private fun text(r: CellRun) = r.output.joinToString("") { it.text }

    @Test fun aRunTheAssistantStartedOutlivesItsScreen() = onMain {
        val cell = id()
        val run = CellRun(context, cell, id(), null)
        val ended = async { AgentRuns.asAgent(cell, false) { run.runNow("python", "import time\nprint('started')\ntime.sleep(3)\nprint('finished')", null) } }
        while ("started" !in text(run)) delay(50)
        run.leave() // the note is left
        assertSame("the next screen finds the same run", run, CellRuns.of(cell))
        // Asked for again with the same code: joined, not started twice.
        assertEquals(RunOutcome.Ok, run.runNow("python", "import time\nprint('started')\ntime.sleep(3)\nprint('finished')", null))
        assertEquals(RunOutcome.Ok, ended.await())
        assertEquals("started\nfinished\n", text(run))
        assertNull("saved, so let go", CellRuns.of(cell))
    }

    /** Its note is left, and it goes on, keeping the app awake: the note opened again shows it, and its notification can stop it. */
    @Test fun aRunOfTheUsersOwnGoesOnToo() = onMain {
        val cell = id(); val note = id()
        val run = CellRun(context, cell, note, null)
        val job = run.start("python", "import time\nprint('started')\ntime.sleep(4)\nprint('finished')", "browser")!!
        while ("started" !in text(run)) delay(50)
        run.leave()
        assertSame(run, CellRuns.of(cell))
        withTimeout(3_000) { while (AgentSessions.working.value.none { it.noteId == note }) delay(20) }
        job.join()
        assertEquals("started\nfinished\n", text(run))
        withTimeout(3_000) { while (CellRuns.of(cell) != null || AgentSessions.working.value.isNotEmpty()) delay(20) }
        val again = run.start("python", "import time\nprint('started')\ntime.sleep(60)", "browser")!!
        while ("started" !in text(run)) delay(50)
        run.leave()
        AgentSessions.stop(note)
        withTimeout(10_000) { again.join() }
        assertEquals(RunOutcome.Stopped, run.result?.outcome)
        withTimeout(3_000) { while (AgentSessions.working.value.isNotEmpty()) delay(20) }
    }

    /** Started and ended at once, over and over: Android ends an app whose service doesn't show itself in time. */
    @Test fun theServiceComesAndGoes() = onMain {
        repeat(5) { AgentService.start(context); delay(150) }
        delay(8_000) // past Android's time limit for it to have shown itself
        val left = context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.id == 71 }
        assertTrue("nothing is being worked on, so nothing says so", left.isEmpty())
    }

    @Test fun aRequestIsKnownWhileItGoesAndLetGoWhenStopped() = onMain {
        val auth = Backend.client.auth
        auth.importSession(UserSession(accessToken = "test", refreshToken = "", expiresIn = 3600, tokenType = "bearer"), autoRefresh = false)
        val note = Backend.createNote("Away").id // a request is about a note there is
        try {
            val session = AgentSessions.of(context, note)
            session.start("What is here?", false, "python")
            assertTrue(session.working)
            assertEquals(listOf(note), AgentSessions.working.value.map { it.noteId })
            AgentSessions.stop(note)
            withTimeout(10_000) { while (session.working) delay(20) }
            assertTrue(session.items.single().state is AgentState.Stopped)
            assertTrue(AgentSessions.working.value.isEmpty())
            assertSame("still there for whoever opens the note", session, AgentSessions.of(context, note))
            AgentSessions.forget()
        } finally {
            Offline.update { it.copy(notes = it.notes - note, phone = it.phone - note) }
            auth.clearSession()
        }
    }

    /** With no account a note is made, read and kept on this phone, and nothing waits to be sent. */
    @Test fun aNoteNeedsNoAccount() = onMain {
        val note = Backend.createNote("Here")
        try {
            Backend.updateNote(note.id) { notes("kept") }
            Backend.createEmptyCell(note.id, 0)
            assertEquals("kept", Backend.note(note.id)?.notes)
            assertEquals(1, Backend.cells(note.id).size)
            val d = Offline.read()
            assertTrue(d.onPhone(note.id))
            assertTrue(d.outbox.isEmpty())
        } finally {
            Offline.update { d -> d.copy(notes = d.notes - note.id, cells = d.cells.filterValues { it.noteId != note.id }, phone = d.phone - note.id) }
        }
    }

    /** The login library drops the login as the app goes to the background; the Assistant needs it there. */
    @Test fun theLoginStaysInTheBackground() = onMain {
        val auth = Backend.client.auth
        auth.importSession(UserSession(accessToken = "test", refreshToken = "", expiresIn = 3600, tokenType = "bearer"), autoRefresh = false)
        try {
            SessionKeeper.onStop(ProcessLifecycleOwner.get())
            delay(500)
            assertEquals("test", Backend.accessToken())
        } finally {
            auth.clearSession()
        }
    }

    @Test fun aNotificationOpensOnlyANote() {
        val note = id()
        OpenedNote.accept(OpenedNote.intent(context, MainActivity::class.java, note))
        assertEquals(note, OpenedNote.take())
        assertNull("once", OpenedNote.take())
        OpenedNote.accept(OpenedNote.intent(context, MainActivity::class.java, "../settings?x=1"))
        assertNull(OpenedNote.take())
        OpenedNote.accept(Intent(Intent.ACTION_MAIN).putExtra("note", note))
        assertNull(OpenedNote.take())
    }
}
