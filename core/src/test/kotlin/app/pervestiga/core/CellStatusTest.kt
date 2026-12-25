package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** As the web's cell-status.test.ts. */
class CellStatusTest {
    private fun run(code: String, outcome: RunOutcome) = LastRun(outcome, "", "", null, null, 1, "browser", codeHash(code), "2026-11-19T10:00:00Z")

    @Test fun saysHowTheLastRunEndedOrThatTheCodeChanged() {
        assertEquals(CellState.Never, cellState("x", null))
        assertEquals(CellState.Ok, cellState("x", run("x", RunOutcome.Ok)))
        assertEquals(CellState.Failed, cellState("x", run("x", RunOutcome.Error)))
        assertEquals(CellState.Failed, cellState("x", run("x", RunOutcome.Timeout)))
        assertEquals(CellState.Stopped, cellState("x", run("x", RunOutcome.Stopped)))
        assertEquals(CellState.Stale, cellState("y", run("x", RunOutcome.Error)))
    }

    @Test fun findsTheFirstFailedCell() {
        assertEquals(3, firstFailed(listOf(CellState.Ok, CellState.Stale, CellState.Failed, CellState.Failed)))
        assertNull(firstFailed(listOf(CellState.Ok, CellState.Never)))
    }

    /** A screen's own list still has the failed run; what is saved since is what counts. */
    @Test fun aFailedCellThatRanAgainIsNotFailed() {
        val t0 = "2026-12-25T10:00:00Z"
        fun cell(outcome: RunOutcome, code: String = "x") = Cell("c", "u", "n", "", "python", code, 0, LastRun(outcome, "", "", null, null, 1, "browser", codeHash("x"), t0), createdAt = t0, updatedAt = t0)
        val shown = listOf(cell(RunOutcome.Error))
        fun states(now: Cell?, running: Boolean = false) = cellStates(shown, LocalData(cells = listOfNotNull(now).associateBy { it.id })) { running }
        assertEquals(listOf(CellState.Failed), states(cell(RunOutcome.Error)))
        assertEquals(listOf(CellState.Ok), states(cell(RunOutcome.Ok)))
        assertEquals(listOf(CellState.Stale), states(cell(RunOutcome.Error, "y")))
        assertEquals(listOf(CellState.Never), states(cell(RunOutcome.Error), running = true))
        assertEquals(listOf(CellState.Failed), states(null))
    }
}
