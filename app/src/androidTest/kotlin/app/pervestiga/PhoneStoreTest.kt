package app.pervestiga

import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.pervestiga.core.OutputBuffer
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.RunResult
import app.pervestiga.data.DataLibrary
import app.pervestiga.data.PhoneStore
import app.pervestiga.run.DeviceRunner
import app.pervestiga.run.PhoneMachines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** A folder on the phone's own storage, connected through the system's folder chooser as a user does, then worked in. */
@RunWith(AndroidJUnit4::class)
class PhoneStoreTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val at = "/sdcard/Documents/PvTest"

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun tap(words: String) {
        val b = device.wait(Until.findObject(By.text(Pattern.compile(words, Pattern.CASE_INSENSITIVE)).clickable(true)), 20_000)
            ?: device.wait(Until.findObject(By.text(Pattern.compile(words, Pattern.CASE_INSENSITIVE))), 5_000)
        assertNotNull("no “$words” on the screen", b)
        b.click()
    }

    private fun choose(): Uri {
        val picked = CompletableFuture<Uri?>()
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        instrumentation.runOnMainSync {
            activity.activityResultRegistry.register("pv-test", ActivityResultContracts.OpenDocumentTree()) { picked.complete(it) }
                .launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/PvTest"))
        }
        tap("use this folder")
        tap("allow")
        return picked.get(30, TimeUnit.SECONDS)!!.also { instrumentation.runOnMainSync { activity.finish() } }
    }

    private fun python(code: String): Pair<RunResult, String> = runBlocking {
        val out = OutputBuffer()
        val r = withContext(Dispatchers.Main) { DeviceRunner.run(context, this, "python", code, onStatus = {}, onOutput = out::add, timeoutMs = 90_000).done.await() }
        r to out.text()
    }

    @After fun clean() {
        PhoneStore.forget()
        shell("rm -rf $at")
    }

    @Test fun worksInAConnectedFolder() = runBlocking {
        shell("rm -rf $at")
        shell("mkdir -p $at/data")
        shell("cp /system/etc/hosts $at/hosts.txt")
        val hosts = shell("cat $at/hosts.txt")
        assertEquals("PvTest", PhoneStore.connect(choose()))
        assertTrue(PhoneStore.folders().single().canEdit)
        assertEquals(setOf("PvTest/data", "PvTest/hosts.txt"), PhoneStore.list("PvTest")!!.map { it.path }.toSet())
        assertEquals(hosts, PhoneStore.read("PvTest/hosts.txt", 1_000_000).toString(Charsets.UTF_8))

        // Create (with a folder that isn't there yet), replace with something shorter, put both back.
        val made = PhoneStore.write("PvTest/notes/a/plan.md", "# Plan\nlong enough".toByteArray())
        assertEquals("PvTest/notes/a/plan.md", made.path)
        assertEquals("# Plan\nlong enough", shell("cat $at/notes/a/plan.md"))
        val changed = PhoneStore.write("PvTest/hosts.txt", "x".toByteArray())
        assertEquals("x", shell("cat $at/hosts.txt"))
        PhoneStore.putBack(changed)
        assertEquals(hosts, shell("cat $at/hosts.txt"))
        PhoneStore.putBack(made)
        assertEquals(null, PhoneStore.stat("PvTest/notes/a/plan.md"))

        // Python opens them by the same path; what it writes is on the phone after the run, and its copies are gone.
        PhoneStore.write("PvTest/data/in.csv", "a,b\n1,2\n3,4\n".toByteArray())
        val (r, text) = python(
            "import pandas as pd, openpyxl, pypdf\n" +
                "d = pd.read_csv('PvTest/data/in.csv')\nd['c'] = d.a + d.b\n" +
                "d.to_csv('PvTest/results/out.csv', index=False)\n" +
                "d.to_excel('PvTest/results/out.xlsx', index=False)\n" +
                "f = open('PvTest/data/in.csv', 'a')\nf.write('5,6\\n')\n" +
                "print(len(d))",
        )
        assertEquals(r.error?.text, RunOutcome.Ok, r.outcome)
        assertTrue(text, text.startsWith("2\n") && "Saved on the phone: PvTest/results/out.csv" in text)
        assertEquals("a,b,c\n1,2,3\n3,4,7\n", shell("cat $at/results/out.csv"))
        assertEquals("a,b\n1,2\n3,4\n5,6\n", shell("cat $at/data/in.csv"))
        assertEquals("Sheet: Sheet1\na\tb\tc\n1\t2\t3\n3\t4\t7", app.pervestiga.core.Office.text("xlsx", PhoneStore.read("PvTest/results/out.xlsx", 1_000_000)))
        assertFalse(File(DataLibrary.workDir(context), "PvTest").exists())
        val byRun = PhoneStore.changedByRun()
        assertEquals(setOf("PvTest/results/out.csv", "PvTest/results/out.xlsx", "PvTest/data/in.csv"), byRun.map { it.path }.toSet())
        byRun.reversed().forEach { PhoneStore.putBack(it) }
        assertEquals("a,b\n1,2\n3,4\n", shell("cat $at/data/in.csv"))
        assertEquals(null, PhoneStore.stat("PvTest/results/out.csv"))

        // The phone's own Linux works in the same folder: what a command changes is there afterwards, and can be put back.
        // (Not on the CI's 32-bit run: ARM code translated on an x86 machine, where one program can't trace another.)
        if (!(android.os.Build.SUPPORTED_ABIS[0].startsWith("x86") && context.applicationInfo.nativeLibraryDir.endsWith("arm"))) {
            val m = PhoneMachines.of(context, "test-note")!!
            suspend fun sh(command: String): String {
                var o = m.run(command, 20.0)
                val text = StringBuilder(o.text)
                while (o.done == null) { o = m.poll(o.job, o.at, 20.0); text.append(o.text) }
                assertEquals("$command\n$text", 0, o.done!!.exit)
                return text.toString()
            }
            // It opens in the one folder connected.
            assertEquals("/work/PvTest", m.jobs().cwd)
            val first = sh("pwd && cat hosts.txt")
            assertTrue(first, first.contains("/work/PvTest\n") && first.contains("127.0.0.1"))
            m.changedOnPhone()
            sh("mkdir -p deep/er && echo made > deep/er/new.txt && printf 'a,b\\n9,9\\n' > data/in.csv && rm hosts.txt")
            assertEquals("made\n", shell("cat $at/deep/er/new.txt"))
            assertEquals("a,b\n9,9\n", shell("cat $at/data/in.csv"))
            assertEquals(null, PhoneStore.stat("PvTest/hosts.txt"))
            val changes = m.changedOnPhone()
            assertEquals(setOf("PvTest/deep/er/new.txt", "PvTest/data/in.csv", "PvTest/hosts.txt"), changes.map { it.path }.toSet())
            changes.reversed().forEach { PhoneStore.putBack(it) }
            assertEquals("a,b\n1,2\n3,4\n", shell("cat $at/data/in.csv"))
            assertEquals(hosts, shell("cat $at/hosts.txt"))
            assertEquals(null, PhoneStore.stat("PvTest/deep/er/new.txt"))
            // The next command finds the folder as it is on the phone now.
            assertTrue(sh("cat data/in.csv; ls hosts.txt; ls deep/er").contains("3,4"))
            PhoneMachines.forget(context, stay = emptySet())
        }

        // Let go: nothing is reachable.
        PhoneStore.disconnect("PvTest")
        assertEquals(null, PhoneStore.list("PvTest"))
        assertTrue(context.contentResolver.persistedUriPermissions.isEmpty())
    }
}
