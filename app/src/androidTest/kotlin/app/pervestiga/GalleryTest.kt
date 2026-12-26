package app.pervestiga

import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pervestiga.core.Cell
import app.pervestiga.core.Note
import app.pervestiga.core.SavedHistory
import app.pervestiga.data.AssistantCache
import app.pervestiga.data.Offline
import app.pervestiga.ui.LocalNav
import app.pervestiga.ui.LocalSignedIn
import app.pervestiga.ui.NoteScreen
import app.pervestiga.ui.PervestigaTheme
import app.pervestiga.ui.t
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import org.junit.runner.RunWith

/** The Assistant's page as someone signed in has it, with a conversation it really had. */
@RunWith(AndroidJUnit4::class)
class GalleryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val json = Json { ignoreUnknownKeys = true }
    private fun asset(name: String) = inst.context.assets.open(name).use { it.reader().readText() }
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(c)).use { it.readBytes() }
    private fun shot(name: String) { Thread.sleep(1500); shell("screencap -p /data/local/tmp/$name.png") }

    @Test fun assistant() {
        val kept = json.parseToJsonElement(asset("gallery-note.json")).jsonObject
        val note = json.decodeFromJsonElement(Note.serializer(), kept.getValue("note"))
        val cells = json.decodeFromJsonElement(ListSerializer(Cell.serializer()), kept.getValue("cells"))
        runBlocking { Offline.update { d -> d.copy(notes = d.notes + (note.id to note), cells = d.cells + cells.associateBy { it.id }) } }
        AssistantCache.keepHere(note.id, json.decodeFromString(SavedHistory.serializer(), asset("gallery-assistant.json")))
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { a ->
            a.onActivity { act ->
                act.enableEdgeToEdge()
                act.setContent {
                    PervestigaTheme {
                        val nav = rememberNavController()
                        CompositionLocalProvider(LocalSignedIn provides true, LocalNav provides nav) {
                            Box(Modifier.fillMaxSize().background(t.bg)) {
                                Column(Modifier.statusBarsPadding()) {
                                    NavHost(nav, "note", Modifier.weight(1f)) { composable("note") { NoteScreen(note.id, nav) } }
                                }
                            }
                        }
                    }
                }
            }
            Thread.sleep(5000); shot("n0")
            for (i in 1..12) {
                if (tap("Wait")) Thread.sleep(3000)
                if (seen("New chat") || seen("Clear") || !seen("Run all")) break
                tap("Assistant"); Thread.sleep(6000)
            }
            for (i in 1..14) { shot("a%02d".format(i))
                shell("input swipe 540 900 540 1500 700") }
        }
    }

    private fun find(n: android.view.accessibility.AccessibilityNodeInfo?, text: String): android.view.accessibility.AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.text?.toString() == text || n.contentDescription?.toString() == text) return n
        for (i in 0 until n.childCount) find(n.getChild(i), text)?.let { return it }
        return null
    }
    private fun seen(text: String) = find(inst.uiAutomation.rootInActiveWindow, text) != null
    private fun tap(text: String): Boolean {
        var n = find(inst.uiAutomation.rootInActiveWindow, text) ?: return false
        while (!n.isClickable) n = n.parent ?: return false
        return n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }
}
