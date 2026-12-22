package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AwayTest {
    private fun done(text: String) = AgentState.Done(listOf(AgentDone("Loading the data", emptyList()), AgentDone(text, emptyList())))

    @Test fun `a finished request is told with its answer, without its Markdown`() {
        val (title, text) = awayText("Fit the model\nand plot it", done("## Result\nThe **accuracy** is `0.91`."))!!
        assertEquals("Done: Fit the model and plot it", title)
        assertTrue(text, "The accuracy is 0.91." in text && "#" !in text && "*" !in text)
    }

    @Test fun `a question is told as one`() {
        val (title, text) = awayText("Train it", done("I can do it two ways.\n\n**Your call:** Which size?\n1. **Small** — quick\n2. **Large** — slower"))!!
        assertEquals("It needs your answer: Train it", title)
        assertEquals("Which size?", text)
    }

    @Test fun `a failure says why, and a stop says nothing`() {
        assertEquals("Couldn't finish: Train it" to "You're offline.", awayText("Train it", AgentState.Failed(emptyList(), "You're offline.")))
        assertNull(awayText("Train it", AgentState.Stopped(emptyList())))
        assertNull(awayText("Train it", AgentState.Working(emptyList(), "Thinking…")))
    }

    @Test fun `a long request is cut to one line`() {
        val t = clipRequest("word ".repeat(40))
        assertTrue(t, t.length <= 60 && t.endsWith("…"))
        assertEquals("short", clipRequest("  short \n"))
    }
}
