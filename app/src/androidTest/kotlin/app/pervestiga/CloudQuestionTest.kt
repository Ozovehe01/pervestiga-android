package app.pervestiga

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.RunPlan
import app.pervestiga.run.CloudQuestions
import app.pervestiga.ui.CloudQuestion
import app.pervestiga.ui.PervestigaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The question before a cell runs in the cloud. */
@RunWith(AndroidJUnit4::class)
class CloudQuestionTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val answers = mutableListOf<String?>()

    @Before fun asks() { CloudQuestions.on = true }
    @After fun asksAgain() { CloudQuestions.on = true }

    private fun show(ok: Boolean = true) = compose.setContent {
        PervestigaTheme {
            CloudQuestion("python", CODE, CloudQuestions.lacks(listOf("torch")), { _, c ->
                if ("gpu" in c) RunPlan("T4 GPU, 16 GB", cost = "Counts as 1 of your 20 GPU runs today.", ok = ok) else RunPlan("CPU", cost = "Free.", ok = ok)
            }) { answers += it }
        }
    }

    @Test fun theMachineChosenIsInTheCodeThatRuns() {
        show()
        compose.onNodeWithText("It needs torch, which isn’t on this phone.").assertIsDisplayed()
        compose.onNodeWithText("Free.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("T4").performScrollTo().performClick()
        compose.onNodeWithText("Counts as 1 of your 20 GPU runs today.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Run in cloud").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, answers.size)
            assertTrue(answers[0]!!, answers[0]!!.contains("# gpu: T4") && answers[0]!!.endsWith(CODE))
            assertTrue(CloudQuestions.on)
        }
    }

    @Test fun cancelRunsNothingAndKeepsAsking() {
        show()
        compose.onNodeWithText("Don’t ask again").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(listOf<String?>(null), answers); assertTrue(CloudQuestions.on) }
    }

    @Test fun dontAskAgainIsKept() {
        show()
        compose.onNodeWithText("Don’t ask again").performScrollTo().performClick()
        compose.onNodeWithText("Run in cloud").performClick()
        compose.runOnIdle { assertEquals(listOf<String?>(CODE), answers); assertFalse(CloudQuestions.on) }
    }

    @Test fun aRunOverTheLimitCantStart() {
        show(ok = false)
        compose.onNodeWithText("Free.").performScrollTo()
        compose.onNodeWithText("Run in cloud").assertIsNotEnabled()
    }

    private companion object { const val CODE = "import torch\nprint(1)" }
}
