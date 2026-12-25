package app.pervestiga

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.Chunk
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.RunResult
import app.pervestiga.core.Stream
import app.pervestiga.ui.PervestigaTheme
import app.pervestiga.ui.RunOutput
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What a run printed, on a real Android (its regular expressions are ICU's, not the JVM's): laid out, folded, and as printed. */
@RunWith(AndroidJUnit4::class)
class PrintedOutputTest {
    @get:Rule val compose = createComposeRule()

    @Test fun laysOutFoldsAndSwitches() {
        val log = (1..40).joinToString("\n") { "step $it loss ${"%.4f".format(java.util.Locale.ROOT, 2.0 / it)}" }
        val out = "=== Scores\n       acc    f1\nsvm   0.91  0.90\nknn   0.88  0.86\n\nBest accuracy: 0.91\n\n$log\n"
        compose.setContent {
            PervestigaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RunOutput(listOf(Chunk(Stream.Stdout, out), Chunk(Stream.Stderr, "x.py:1: UserWarning: old\nx.py:1: UserWarning: old\n")), "", false, RunResult(RunOutcome.Ok, null, 1200))
                }
            }
        }
        for (text in listOf("Scores", "acc", "svm", "0.88", "Best accuracy")) compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText("Show 30 more rows").performClick()
        compose.onNodeWithText("Show 30 more rows").assertDoesNotExist()
        compose.onNodeWithText("Show all of the output").performScrollTo().performClick()
        compose.onNodeWithText("1 message from the libraries").performScrollTo().performClick()
        compose.onNodeWithText("x.py:1: UserWarning: old ×2").assertExists()
        compose.onNodeWithText("As printed").performScrollTo().performClick()
        compose.onNodeWithText("Laid out").assertExists()
        compose.onNodeWithText("Scores").assertDoesNotExist()
    }

    /** A run may start and end between two frames, into the same list: what is shown is what it printed. */
    @Test fun aRunThatEndsAtOnceIsShown() {
        val out = mutableStateListOf(Chunk(Stream.Stdout, "first\n"))
        var running by mutableStateOf(false)
        compose.setContent { PervestigaTheme { RunOutput(out, "", running, RunResult(RunOutcome.Ok, null, 1)) } }
        compose.onNodeWithText("first").assertExists()
        compose.runOnUiThread { running = true; out.clear(); out += Chunk(Stream.Stdout, "second\n"); running = false }
        compose.onNodeWithText("second").assertExists()
        compose.onNodeWithText("first").assertDoesNotExist()
    }
}
