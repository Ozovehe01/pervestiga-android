package app.pervestiga.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// A note's cells in the phone's Linux: what the terminal installed, they import, in the same folder.
class CellTest {
    companion object {
        private val dir = Files.createTempDirectory("cells").toFile()
        private lateinit var box: LinuxBox
        @BeforeClass @JvmStatic fun setUp() {
            box = testBox(File(dir, "linux"))
            box.prepare()
        }
        @AfterClass @JvmStatic fun tearDown() { for (n in 1..20) { if (runCatching { dir.deleteRecursivelyNoFollow() }.isSuccess) return; Thread.sleep(100) }; dir.deleteRecursivelyNoFollow() }

        /** A package as pip takes one, with a module that says [says]. */
        private fun wheel(at: File, name: String, says: String) = ZipOutputStream(File(at, "$name-1.0-py3-none-any.whl").outputStream()).use { z ->
            for ((path, text) in listOf(
                "$name/__init__.py" to "says = '$says'\n",
                "$name-1.0.dist-info/METADATA" to "Metadata-Version: 2.1\nName: $name\nVersion: 1.0\n",
                "$name-1.0.dist-info/WHEEL" to "Wheel-Version: 1.0\nGenerator: test\nRoot-Is-Purelib: true\nTag: py3-none-any\n",
                "$name-1.0.dist-info/RECORD" to "$name/__init__.py,,\n$name-1.0.dist-info/METADATA,,\n$name-1.0.dist-info/WHEEL,,\n$name-1.0.dist-info/RECORD,,\n",
            )) { z.putNextEntry(ZipEntry(path)); z.write(text.toByteArray()); z.closeEntry() }
        }
    }

    private val tmp = Files.createTempDirectory(dir.toPath(), "t").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val m = PhoneMachine(box, File(tmp, "note"), scope, { emptyList() })
    private val work = File(tmp, "note/work/files").apply { mkdirs() }
    private val out = File(tmp, "out")

    private fun sh(command: String): String = runBlocking {
        var o = m.run(command, 20.0, 60, null)
        val text = StringBuilder(o.text)
        while (o.done == null) { o = m.poll(o.job, o.at, 20.0, null); text.append(o.text) }
        assertEquals(text.toString(), 0, o.done?.exit)
        text.toString()
    }

    private class Ran(val end: CellEnd, val out: String, val err: String)
    private fun cell(code: String, needs: List<String> = emptyList(), get: Map<String, String> = emptyMap(), own: Boolean = true, timeoutMs: Long? = 60_000) = runBlocking {
        val o = StringBuffer(); val e = StringBuffer()
        Ran(m.cell(code, out, needs, get, own, timeoutMs, onError = { e.append(it) }) { o.append(it) }, o.toString(), e.toString())
    }

    /** GitHub connected in the app is connected everywhere: gh is the same program in a terminal, in a cell's command and to a cell's Python. */
    @Test fun ghIsTheAppsEverywhere() {
        val ours = "/usr/local/lib/pervestiga/bin/.open/gh"
        assertEquals(ours, sh("type -P gh").trim())
        val r = cell("!type -P gh\nimport shutil, subprocess\nprint(shutil.which('gh'))\nprint(subprocess.run('command -v gh', shell=True, capture_output=True, text=True).stdout.strip())")
        assertNull(r.err, r.end.error)
        assertEquals(List(3) { ours }, r.out.trim().lines().map { it.trim() })
    }

    @Test fun whatTheTerminalInstalledACellImports() {
        wheel(work, "pvthing", "from the terminal")
        // Without it nothing runs, and the error names it.
        val before = cell("open('ran', 'w')\nimport pvthing", needs = listOf("pvthing"))
        assertEquals("ModuleNotFoundError: No module named 'pvthing'", before.end.error)
        assertFalse(File(work, "ran").exists())
        sh("pip install -q ./pvthing-1.0-py3-none-any.whl")
        val r = cell("import pvthing, sys\nprint(pvthing.says)\nprint('aside', file=sys.stderr)\nopen('results.txt', 'w').write('made')\n1 + 1", needs = listOf("pvthing"))
        assertNull(r.end.error)
        assertEquals("from the terminal\n2\n", r.out)
        assertEquals("aside\n", r.err)
        // One folder: what the cell wrote, the terminal reads.
        assertEquals("made", sh("cat results.txt"))
    }

    @Test fun whatTheBuiltInPythonHasIsInstalledOnce() {
        wheel(tmp.resolve("note/work/files"), "pvready", "ready")
        val get = mapOf("pvready" to "./pvready-1.0-py3-none-any.whl", "json" to "never")
        val first = cell("import pvready\nprint(pvready.says)", get = get)
        assertNull(first.end.error)
        assertEquals("ready\n", first.out)
        assertTrue(first.err, first.err.startsWith("Installing ./pvready-1.0-py3-none-any.whl (first use only)"))
        assertEquals("", cell("import pvready", get = get).err)
        val no = cell("print('ran')", get = mapOf("pvnone" to "./no-such.whl"))
        assertTrue("${no.end.error}", "couldn't be installed" in no.end.error!!)
        assertEquals("", no.out)
    }

    /** What a cell has without asking, a program run in the terminal has, and so has a file of the note that a cell imports. */
    @Test fun whatCellsHaveTheTerminalHas() {
        val said = LinuxBox::class.java.getResource("/linux/pv_lacking.py")!!.readText()
        val names = Regex("\"(\\w+)\": \"([\\w-]+)\"").findAll(said.substringAfter("PACKAGES = {").substringBefore("}")).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(app.pervestiga.core.builtInPackages((app.pervestiga.core.DEVICE_PYTHON + app.pervestiga.core.PHONE_PYTHON).joinToString("\n") { "import $it" }), names)

        for (name in listOf("seaborn", "bokeh", "altair")) wheel(work, name, "$name is here")
        val here = "export PIP_NO_INDEX=1 PIP_FIND_LINKS=/work; "
        File(work, "plot.py").writeText("import seaborn\nfrom bokeh import says\nprint(seaborn.says, says)\n")
        assertEquals("Installing seaborn, bokeh (first use only)…\nseaborn is here bokeh is here\n", sh(here + "python3 plot.py"))
        assertEquals("seaborn is here bokeh is here\n", sh("python3 plot.py"))
        // One that is only looked for isn't installed, nor one a library would like to have.
        assertEquals("None\n", sh(here + "python3 -c 'import importlib.util; print(importlib.util.find_spec(\"altair\"))'"))
        File(work, "lib-packages").mkdirs(); File(work, "lib-packages/likes.py").writeText("try:\n    import altair\nexcept ImportError:\n    print('without')\n")
        assertEquals("without\n", sh(here + "PYTHONPATH=lib-packages python3 -c 'import likes'"))
        // An environment of the user's own is left to them.
        assertTrue("No module named 'altair'" in sh(here + "python3 -m venv --without-pip mine && mine/bin/python3 -c 'import altair' || true"))
        // One that can't be had says why, and Python says the rest.
        sh(here + "python3 -c 'import openpyxl' || true").let { assertTrue(it, it.startsWith("Installing openpyxl (first use only)…") && "openpyxl couldn't be installed" in it && "No module named 'openpyxl'" in it) }

        File(work, "charts.py").writeText("import altair\nprint(altair.says)\n")
        val r = cell("import os\nos.environ.update(PIP_NO_INDEX='1', PIP_FIND_LINKS='/work')\nimport charts")
        assertNull(r.end.error)
        assertEquals("altair is here\n", r.out)
        assertEquals("Installing altair (first use only)…\n", r.err)
    }

    @Test fun itIsACellOfTheNote() {
        File(work, "cells").mkdirs()
        File(work, "cells/helper.py").writeText("def twice(x): return 2 * x\n")
        File(work, "cells/random.py").writeText("raise SystemExit('the wrong one')\n")
        File(work, "datasets").mkdirs(); File(work, "datasets/a.csv").writeText("x\n1\n")
        val r = cell("import random, helper\nprint(helper.twice(21), __name__)\n!echo \"shell in \$PWD\"\nx = !ls cells\nprint(x)", needs = listOf("helper"))
        assertNull(r.end.error)
        assertEquals("42 __main__\nshell in /work\n['helper.py', 'random.py']\n", r.out)
        assertFalse(File(work, "cells/__pycache__").exists())
        // A folder of data isn't the library of its name.
        assertEquals("ModuleNotFoundError: No module named 'datasets'", cell("import datasets", needs = listOf("datasets")).end.error)
        // Its error says the cell's own line; what it named for the Data library is where the phone finds it.
        val bad = cell("a = 1\n\nraise ValueError('no')").end.error!!
        assertTrue(bad, "File \"<exec>\", line 3" in bad && bad.trimEnd().endsWith("ValueError: no"))
        assertNull(cell("open('kept.csv', 'w').write('x\\n1\\n')\nsave_data('kept.csv')\nlog(loss=0.5)").end.error)
        val manifest = File(out, "manifest.json").readText()
        assertTrue(manifest, File(work, "kept.csv").path in manifest && "loss" in manifest)
    }

    @Test fun anEnvironmentInTheFolderIsUsed() {
        sh("python3 -m venv --without-pip .venv && (cd .venv/lib/python3.*/site-packages && echo 'says = 1' > pvenv.py)")
        assertEquals("1 /work/.venv\n", cell("import pvenv, sys\nprint(pvenv.says, sys.prefix)", needs = listOf("pvenv")).out)
    }

    @Test fun itEndsWhenItIsStoppedOrItsTimeIsUp() = runBlocking {
        val slow = "import time\nprint('on')\ntime.sleep(30)\nopen('late', 'w')"
        val limited = cell(slow, timeoutMs = 4_000)
        assertTrue(limited.end.timedOut)
        assertEquals("on\n", limited.out)
        val said = StringBuffer()
        val run = async(Dispatchers.IO) { try { m.cell(slow, out) { said.append(it) }; "ended" } catch (_: CancellationException) { "stopped" } }
        while (said.isEmpty()) delay(50)
        assertTrue(m.busy)
        m.stopAll()
        assertEquals("stopped", run.await())
        assertFalse(m.busy)
        assertFalse(File(work, "late").exists())
        // Ended from outside, it says so rather than nothing.
        assertEquals("Python stopped unexpectedly (exit 3).", cell("import os\nos._exit(3)").end.error)
    }
}
