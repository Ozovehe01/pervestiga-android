package app.pervestiga

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pervestiga.data.GitHub
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The GitHub connection is the phone's own: kept sealed, there after a restart, for every note, and gone when it is let go. */
@RunWith(AndroidJUnit4::class)
class GitHubKeyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @After fun gone() = GitHub.forget()

    @Test fun keptSealedUntilItIsLetGo() {
        GitHub.keep("gho_test_key", "ada", 7)
        GitHub.closed()
        assertEquals("gho_test_key", GitHub.key())
        assertFalse(context.getSharedPreferences("github", 0).all.values.any { "gho_test_key" in it.toString() })
        runBlocking { GitHub.status() }.let { assertTrue(it.connected); assertEquals("ada", it.login) }
        for (own in listOf(false, true)) GitHub.settings(own).let { assertTrue(it, "ada" in it && "gho_test_key" !in it) }
        GitHub.signedOut()
        assertEquals("gho_test_key", GitHub.key())
        runBlocking { GitHub.disconnect() }
        assertEquals(null, GitHub.key())
        assertFalse(GitHub.wasConnected)
    }
}
