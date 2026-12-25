package app.pervestiga

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.data.GitHub
import app.pervestiga.ui.GitHubNeeded
import app.pervestiga.ui.PervestigaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A command that needs GitHub before it is connected: the user is told, and can connect there. */
@RunWith(AndroidJUnit4::class)
class GitHubNeededTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @Before fun none() { GitHub.forget(); GitHub.answered(true) }
    @After fun gone() = none()

    @Test fun saysSoAndIsAnswered() {
        compose.setContent { PervestigaTheme { GitHubNeeded() } }
        compose.onNodeWithText("Connect GitHub to continue").assertDoesNotExist()
        GitHub.need("ada/notes", writes = true, own = true)
        compose.onNodeWithText("GitHub isn’t connected yet. Connect it to save to ada/notes.").assertIsDisplayed()
        compose.onNodeWithText("Not now").performClick()
        compose.runOnIdle { assertEquals(null, GitHub.needed.value) }
        // The Assistant's next try doesn't ask again; the user's own command does.
        GitHub.need("ada/notes", writes = true, own = false)
        compose.runOnIdle { assertEquals(null, GitHub.needed.value) }
        GitHub.need("ada/notes", writes = true, own = true)
        compose.onNodeWithText("Connect GitHub to continue").assertIsDisplayed()
        GitHub.keep("gho_test_key", "ada", 7)
        app.pervestiga.data.Connections.changed("GitHub connected.")
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Run the command again to finish.").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(null, GitHub.needed.value) }
        app.pervestiga.data.Connections.consumeMessage()
    }
}
