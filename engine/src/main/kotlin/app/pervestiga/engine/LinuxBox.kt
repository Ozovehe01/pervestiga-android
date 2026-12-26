package app.pervestiga.engine

import app.pervestiga.core.Tty
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.tukaani.xz.SeekableFileInputStream
import org.tukaani.xz.SeekableXZInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** How a command ended. [exit] is its exit code; null when it was stopped. [cwd]: the folder it left the shell in. */
data class CommandEnd(val exit: Int?, val timedOut: Boolean, val cwd: String, val elapsedMs: Long, /** The variables it exported, for the next command ([LinuxBox.run]'s kept). */ val kept: String = "")

/**
 * A Linux machine inside the app, without root: Debian with Python and pip, the same system the cloud
 * machine starts from, in a folder of the app's own, run by PRoot, which answers every path a program
 * asks for from that folder; on phones by a faster one ([Fast]). The workspace is /work in it; the rest of the phone, and of the app, isn't there.
 * Debian's other everyday tools are installed the first time they are asked for (resources/linux/get).
 *
 * Android lets an app run programs only from its native library folder. PRoot and its loader are there
 * (scripts/fetch-linux.sh), and the loader maps the Linux programs in, so they never need to be
 * "run" by Android itself.
 *
 * This keeps a command to its own files; it is not a wall against a program written to break out
 * (it runs as the app's user). So nothing secret is ever put inside: the GitHub sign-in stays outside.
 */
class LinuxBox(
    private val proot: File,
    /** PRoot's own settings: where its loader and libraries are (Android); empty for the build machine's PRoot. */
    private val prootEnv: Map<String, String>,
    private val prootArgs: List<String>,
    /** The system's files, .tar.xz (scripts/linux-image.py). */
    private val image: File,
    /** The machine's own folder: its files (root/), PRoot's temporary ones (tmp/). */
    private val home: File,
    /** Sends a signal to a process of the app. */
    private val signal: (pid: Int, signal: Int) -> Unit,
    /** The network's own name servers now, asked before the two that answer everywhere. */
    private val names: () -> List<String> = { emptyList() },
    /** git's settings in it now ([GitGate]), or those for what the user runs themselves (true); null leaves them. */
    private val git: (own: Boolean) -> String? = { null },
    /** The folders of the notes, whose homes and working copies it runs with. */
    private val notes: File? = null,
    /** The engine of the phones. PRoot is for computers: the emulator and the tests. */
    private val fast: Fast? = null,
    /** Where the phone's own files are, on a disk that is no Linux one. */
    private val files: File? = null,
) {
    /**
     * pvroot/: it answers a program's calls inside the program, where PRoot stops the program for each one, so
     * work with many files or many programs takes a fraction of the time. For 64-bit ARM phones.
     */
    class Fast(/** Starts the system's programs. */ val launcher: File, /** What it puts in them. */ val library: File)

    val root = File(home, "root")
    private val made = File(home, "made")
    /** Where PRoot keeps a file that has several names, each a link to it: in one place, or it goes with the folder of the first (uv, pnpm, git). */
    private val shared = File(root, ".l2s")
    /** That place while there is no system. The notes' home folders and working copies outlive one, and so do their files in it. */
    private val sharedKept = File(home, "shared")
    private val gathered = File(home, "gathered")
    /** The system in [image], by the size of what is in it: packed another way, it is the same one and what the user installed stays. */
    private val version by lazy { "system " + SeekableXZInputStream(SeekableFileInputStream(image)).use { it.length() } + "-$LAYOUT" }

    /** Whether this phone can have it (the programs were shipped for its chip). */
    val available: Boolean get() = (fast?.launcher ?: proot).canExecute() && image.isFile
    val ready: Boolean get() = available && made.isFile && made.readText().let { it == version || it.matches(EARLIER) }

    /** [program] of the system, not started yet, with [binds] seen at their places in it. */
    private fun program(binds: List<Pair<String, File>>, program: List<String>): ProcessBuilder {
        fast?.let { return fastProgram(it, binds, program) }
        return ProcessBuilder(listOf(proot.path) + prootArgs + listOf("-0", "-r", root.path, "-b", "/dev", "-b", "/proc", "-b", "/sys") + binds.flatMap { (at, f) -> listOf("-b", "${f.path}:$at") } + listOf("-w", "/") + program).apply {
            environment().clear()
            environment()["PROOT_TMP_DIR"] = File(home, "tmp").apply { mkdirs() }.path
            // By the path PRoot itself has for it: it compares them as they are written.
            environment()["PROOT_L2S_DIR"] = shared.apply { mkdirs() }.canonicalPath
            environment().putAll(prootEnv)
        }
    }

    /** In the one line the engine is told its folders in: its own signs in their names are only names. */
    private fun quoted(name: String) = name.replace(Regex("[\\\\;=!]")) { "\\" + it.value }

    private fun fastProgram(one: Fast, binds: List<Pair<String, File>>, program: List<String>): ProcessBuilder {
        val system = root.canonicalPath // it compares paths with what Android's kernel says
        val loader = "usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1"
        val libraries = listOf("usr/lib/aarch64-linux-gnu", "usr/lib", "usr/local/lib").joinToString(":") { "$system/$it" }
        val phone = files?.canonicalPath
        // "!": a folder on the phone's own storage, where it makes up for what Android refuses, as PRoot does (proot/phone_files.c).
        val seen = binds.map { (at, f) -> f.canonicalPath.let { real -> "${quoted(at)}=${quoted(real)}" + if (phone != null && (real == phone || real.startsWith("$phone/"))) "!" else "" } }
        // An app's new files are its own alone; those of a Linux computer can be read by others.
        return ProcessBuilder(listOf(one.launcher.path, "$system/$loader", "--library-path", libraries, "--preload", one.library.path, "$system/usr/bin/env", "/bin/sh", "-c", "umask 022; exec \"$0\" \"$@\"") + program).directory(File(system)).apply {
            environment().clear()
            environment().putAll(mapOf(
                "FR_ROOT" to system, "FR_SHIM" to one.library.path, "FR_LAUNCH" to one.launcher.path, "FR_LIBPATH" to libraries, "FR_EXE" to "/usr/bin/env", "PATH" to "/usr/bin:/bin",
                "FR_BINDS" to (listOf("/dev/fd=/proc/self/fd", "/dev/stdin=/proc/self/fd/0", "/dev/stdout=/proc/self/fd/1", "/dev/stderr=/proc/self/fd/2") + seen).joinToString(";"),
            ))
        }
    }

    /** Unpacks the machine the first time (a few seconds, nothing downloaded). Installed programs stay until [reset]. */
    @Synchronized
    fun prepare() {
        if (ready) { gather(); return tools(root) }
        check(available) { "Linux isn't available on this phone" }
        val fresh = File(home, "root.new")
        fresh.deleteRecursivelyNoFollow()
        image.inputStream().use { untar(it, fresh) }
        File(fresh, "work").mkdirs()
        // Debian's installer, as this machine can run it: no user of its own to drop to, nothing it doesn't need.
        File(fresh, "etc/apt/apt.conf.d/99pervestiga").writeText("APT::Sandbox::User \"root\";\nAPT::Install-Recommends \"false\";\nAcquire::Languages \"none\";\nDpkg::Use-Pty \"0\";\nAPT::Get::Assume-Yes \"true\";\n")
        tools(fresh)
        // What the user keeps in their home there (sign-ins, settings, keys) outlives a new system; what was built for the old one doesn't.
        val before = File(root, "root")
        if (before.isDirectory) for (f in before.listFiles().orEmpty()) if (f.name !in BUILT) {
            val to = File(fresh, "root/${f.name}")
            to.deleteRecursivelyNoFollow()
            f.renameTo(to)
        }
        keepShared()
        root.deleteRecursivelyNoFollow()
        check(fresh.renameTo(root)) { "Couldn't set up Linux on this phone" }
        sharedKept.renameTo(shared)
        gather()
        made.writeText(version)
    }

    /** Once, before anything runs in it: what versions before kept elsewhere. */
    private fun gather() {
        if (gathered.isFile) return
        // Should it fail, everything is as it was, and the next start tries again: it never keeps the terminal from opening.
        runCatching { gatherShared(listOfNotNull(root, notes), shared); gathered.writeText("") }
    }

    /** The programs this machine gets by itself, and what opens a page or a file on the phone: written again when an update of the app changed them. */
    private fun tools(system: File) {
        if (runCatching { OWN.all { File(system, "usr/local/lib/pervestiga/$it").readText() == part(it) } }.getOrDefault(false)) return
        val tools = File(system, "usr/local/lib/pervestiga").apply { mkdirs() }
        for (name in OWN) File(tools, name).apply { writeText(part(name)); setExecutable(true, false) }
        File(tools, "phone").delete() // an earlier version's
        // Every Python reads this as it starts: what cells have without asking, the terminal's programs have too.
        for (python in File(system, "usr/local/lib").listFiles { f -> f.name.startsWith("python3") }.orEmpty()) File(python, "site-packages").takeIf { it.isDirectory }?.let { at ->
            File(at, "pervestiga.pth").writeText("import os, sys; sys.path.append('/$HERE'); os.path.isfile('/$HERE/pv_lacking.py') and __import__('pv_lacking').watch(); sys.path.remove('/$HERE')\n")
        }
        val bin = File(tools, "bin").apply { deleteRecursivelyNoFollow(); mkdirs() }
        fun link(name: String, to: String) = java.nio.file.Files.createSymbolicLink(File(bin, name).toPath(), File(to).toPath())
        for (name in Regex("NAMES=\"([^\"]+)\"").find(part("get"))!!.groupValues[1].split(' ').distinct()) link(name, "../get")
        // What opens a page comes before any other of its name: the others look for a screen in here (pv_shell.sh).
        File(bin, ".open").mkdirs()
        for (name in listOf("open", "xdg-open", "sensible-browser", "www-browser", "x-www-browser")) link(".open/$name", "../../open")
        // And GitHub's own program, which goes by the user's connection (resources/linux/gh).
        link(".open/gh", "../../gh")
        // So does Debian's installer, which finds nothing until it has the list of what there is.
        for (name in listOf("apt", "apt-get", "apt-cache")) link(".open/$name", "../../get")
        File(bin, "sudo").apply { writeText("#!/bin/sh\n# Everything here is already done as root.\nwhile [ \"${'$'}{1#-}\" != \"${'$'}1\" ]; do shift; done\nexec \"${'$'}@\"\n"); setExecutable(true, false) }
    }

    /** What is seen in place of the phone's files until they are open. Looking into it is asking for them (the app watches it). */
    val closed = File(root, "usr/local/lib/pervestiga/closed")

    /**
     * The phone's own files, at the places Android's programs know them by. The user opens them (Android asks), and
     * what is running then has them at once: these are links, looked up each time, to where the files always are
     * ([PHONE]) or, until then, to a folder that says how to open them. Without that, Android shows an app its
     * folders with nothing in them, which reads as if there were no files.
     */
    @Synchronized
    fun phoneFiles(open: Boolean) {
        if (!root.isDirectory) return
        val shut = closed.apply { mkdirs() }
        File(shut, "WAITING FOR ANDROID.txt").let { if (!it.isFile) it.writeText("Android is asking the user to let this terminal see the phone's files. Once they allow it the files are here, in /sdcard: look again then, nothing has to be started again. If they said no, using /sdcard asks them again.\n") }
        val to = File(if (open) PHONE else "/" + closed.relativeTo(root).path).toPath()
        File(root, "storage/emulated").mkdirs()
        File(root, PHONE).mkdirs()
        for (name in listOf("sdcard", "storage/emulated/0")) {
            val at = File(root, name).toPath()
            if (runCatching { java.nio.file.Files.readSymbolicLink(at) == to }.getOrDefault(false)) continue
            // Made beside it and moved over: never a moment without it.
            val next = File(root, "$name.new").toPath()
            java.nio.file.Files.deleteIfExists(next)
            java.nio.file.Files.createSymbolicLink(next, to)
            if (java.nio.file.Files.isDirectory(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) at.toFile().deleteRecursivelyNoFollow()
            java.nio.file.Files.move(next, at, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
    }

    /**
     * A note's own home folder ([at], given to [run] as /root), so a sign-in made in one note is not in the
     * others; what is installed with apt, pip and npm is still shared. The notes had one between them before:
     * the first to run something keeps it.
     */
    @Synchronized
    fun homeAt(at: File): File {
        prepare()
        val madeFor = File("${at.path}.made")
        if (!at.isDirectory) {
            at.parentFile?.mkdirs()
            val shared = File(root, "root")
            if (shared.list().orEmpty().any { it !in setOf(".bashrc", ".profile", ".wget-hsts") } && shared.renameTo(at)) shared.mkdirs() else at.mkdirs()
            for (name in listOf(".bashrc", ".profile")) if (!File(at, name).exists()) runCatching { File(root, "usr/share/base-files/dot$name").copyTo(File(at, name)) }
        } else if (madeFor.takeIf { it.isFile }?.readText() != version) for (name in BUILT) File(at, name).deleteRecursivelyNoFollow()
        madeFor.writeText(version)
        return at
    }

    /** Out of the system before it goes; stopped half way, the rest is done the next time. */
    private fun keepShared() {
        if (shared.isDirectory && !shared.renameTo(sharedKept)) shared.listFiles().orEmpty().forEach { it.renameTo(File(sharedKept, it.name)) }
    }

    /** A new machine: everything installed in it goes; workspaces aren't in it. */
    @Synchronized
    fun reset() {
        made.delete()
        keepShared()
        root.deleteRecursivelyNoFollow()
    }

    /**
     * The user lets Pervestiga into their GitHub repositories on GitHub's own page, asked for by GitHub's own program:
     * [onCode] is given the code to type there, [onSaid] what is printed before it. Returns the key GitHub gives. It is
     * never printed, and nothing of it stays in the system.
     */
    suspend fun askGitHub(onSaid: (String) -> Unit, onCode: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val at = File(home, "github")
        at.deleteRecursivelyNoFollow() // left by an app that was closed meanwhile
        at.mkdirs()
        try {
            val printed = StringBuilder()
            var code: String? = null
            val end = run(
                "gh --version >/dev/null && gh ${app.pervestiga.core.GITHUB_ASK.joinToString(" ")} </dev/null && gh auth token --hostname github.com > $WORK/key",
                at, timeoutMs = 16 * 60_000L, env = mapOf("HOME" to WORK, "GH_CONFIG_DIR" to WORK, "GH_PROMPT_DISABLED" to "1", "GH_NO_UPDATE_NOTIFIER" to "1"),
            ) { text ->
                printed.append(text)
                if (code == null) app.pervestiga.core.gitHubCode(printed.toString())?.let { code = it; onCode(it) } ?: onSaid(app.pervestiga.core.plainOutput(printed.toString()).trim().substringAfterLast('\n').trim())
            }
            val key = File(at, "key").takeIf { end.exit == 0 && it.isFile }?.readText()?.trim().orEmpty()
            key.ifEmpty {
                throw app.pervestiga.core.FriendlyException(
                    if (code == null) "GitHub couldn’t be asked. Check your connection and try again." else if ("denied" in printed) "GitHub wasn’t connected: it was cancelled there." else "The code ran out before it was allowed. Try again.",
                )
            }
        } finally { withContext(NonCancellable) { at.deleteRecursivelyNoFollow() } }
    }

    /**
     * Runs [command] in [workspace] (seen as /work), from [cwd]. Output, stdout and stderr together as
     * a terminal shows them, comes as it's written. Cancelling, or the time limit, stops the
     * command and everything it started. [kept]: what an earlier command left exported ([CommandEnd.kept]).
     * [folders]: more folders, each seen at its place in the machine. [input] is what it reads (the terminal's typed keys); null: nothing.
     * [onError]: its errors, apart from the rest; null: together.
     * [tty]: it runs in a terminal of this many columns and lines, so programs talk to a person: they ask, colour and redraw.
     */
    suspend fun run(
        command: String,
        workspace: File,
        cwd: String = WORK,
        timeoutMs: Long? = null,
        env: Map<String, String> = emptyMap(),
        kept: String = "",
        folders: Map<String, File> = emptyMap(),
        input: kotlinx.coroutines.channels.ReceiveChannel<String>? = null,
        tty: Tty? = null,
        onError: ((String) -> Unit)? = null,
        onOutput: (String) -> Unit,
    ): CommandEnd = withContext(Dispatchers.IO) {
        prepare()
        fun setting(path: String, now: String) = File(root, path).let { f -> if (runCatching { f.readText() }.getOrNull() != now) runCatching { f.writeText(now) } }
        // Android has no /etc/resolv.conf to copy. Three are read, so the last always answers anywhere.
        setting("etc/resolv.conf", (names().take(2) + "1.1.1.1" + "8.8.8.8").distinct().take(3).joinToString("") { "nameserver $it\n" })
        git(false)?.let { setting("etc/gitconfig", it) }
        val tmp = File(home, "tmp").apply { mkdirs() }
        val after = File(tmp, "run-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        File(after, "shell").writeText(part("shell"))
        File(after, "cwd").writeText(cwd)
        File(after, "command").writeText(command)
        if ("PV_OWN" in env) File(after, "own").writeText(git(true).orEmpty())
        if (tty != null) File(after, "size").writeText("cols ${tty.columns} rows ${tty.lines}")
        for (at in listOf(AFTER, CELL_JOB, CELL_OUT)) File(root, at).mkdirs() // PRoot would make it itself, as a folder nobody can open
        // The faster engine's own settings are in each program's environment: those of this run, never an earlier one's.
        if (kept.isNotEmpty()) File(after, "env").writeText(kept.lineSequence().filterNot { it.startsWith("declare -x FR_") }.joinToString("\n"))
        val started = System.nanoTime()
        val stopping = java.util.concurrent.atomic.AtomicBoolean() // PRoot's own words about being stopped aren't the command's
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        val p = program(
            listOf(WORK to workspace) + (folders + standIns()).toList() + (AFTER to after),
            listOf("/usr/bin/env", "-i") + (BASE_ENV + mapOf("PV_HOME" to AFTER, "PV_RUN" to AFTER, "PV_WORKDIR" to WORK) + env).map { (k, v) -> "$k=$v" } + if (tty != null) listOf("/usr/bin/script", "-qefc", "exec /bin/bash $AFTER/shell", "/dev/null") else listOf("/bin/bash", "$AFTER/shell"),
        ).redirectErrorStream(onError == null).start()
        try {
            coroutineScope {
                val ended = CompletableDeferred<Unit>()
                val errors = onError?.let { said -> async { p.errorStream.use { read(it) { text -> if (!stopping.get()) said(text) } } } }
                val reader = async { p.inputStream.use { read(it) { text -> if (!stopping.get()) onOutput(text) } }; errors?.await(); ended.complete(Unit) }
                // The command is over, and so is what it left running, which would hold the output open. PRoot ends that itself, unless Android ended PRoot.
                val watcher = async {
                    while (p.isAlive) delay(if (fast != null) 50 else 250)
                    end(after)
                    if (p.exitValue() == KILLED) for (one in left()) runCatching { signal(one, SIGKILL) }
                }
                val writer = async {
                    runCatching { p.outputStream.bufferedWriter().use { w -> if (input != null) for (line in input) SIZE.matchEntire(line)?.let { m -> fit(after, m.groupValues[2], m.groupValues[1]) } ?: run { w.write(line); w.flush() } } }
                }
                val inTime = try {
                    if (timeoutMs == null) { ended.await(); true } else withTimeoutOrNull(timeoutMs) { ended.await() } != null
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Stopped here, while its output is still being read: that read ends only when the command does.
                    stopping.set(true)
                    withContext(NonCancellable) { stop(p, after) }
                    throw e
                }
                if (!inTime) { stopping.set(true); stop(p, after) }
                writer.cancel()
                reader.await()
                watcher.cancel()
                p.waitFor(5, TimeUnit.SECONDS)
                fun left(name: String) = runCatching { File(after, name).readText().trimEnd('\n') }.getOrDefault("")
                val now = left("cwd").ifEmpty { cwd }
                CommandEnd(if (inTime) p.exitValue() else null, !inTime, now, elapsed(), left("env").ifEmpty { kept })
            }
        } finally {
            stopping.set(true)
            withContext(NonCancellable) { stop(p, after) }
            if (runCatching { p.exitValue() }.getOrNull() == KILLED) for (one in left()) runCatching { signal(one, SIGKILL) }
            after.deleteRecursivelyNoFollow()
        }
    }

    /** The terminal's new size, told to the program in it by another of this Linux's own. */
    private fun fit(run: File, columns: String, lines: String) {
        File(run, "size").writeText("cols $columns rows $lines")
        val at = File(run, "tty").takeIf { it.exists() } ?: return // it is only starting: the shell reads the size itself
        program(emptyList(), listOf("/usr/bin/stty", "-F", at.readText().trim(), "cols", columns, "rows", lines)).redirectErrorStream(true)
            .start().run { outputStream.close(); if (!waitFor(5, TimeUnit.SECONDS)) destroyForcibly() }
    }

    /** What Linux programs expect and Android keeps from an app: memory shared between programs, and a few files about the machine. */
    private fun standIns(): Map<String, File> {
        val made = File(home, "stand-ins").apply { mkdirs() }
        val out = linkedMapOf("/dev/shm" to File(made, "shm").apply { mkdirs() })
        val cpus = Runtime.getRuntime().availableProcessors()
        val up = System.nanoTime() / 1_000_000_000
        for ((name, text) in mapOf(
            "loadavg" to "0.10 0.10 0.10 1/200 1000\n",
            "uptime" to "$up.00 $up.00\n",
            "version" to "Linux version 6.1.0 (pervestiga) #1 SMP\n",
            "stat" to "cpu  100 0 100 1000 0 0 0 0 0 0\n" + (0 until cpus).joinToString("") { "cpu$it 100 0 100 1000 0 0 0 0 0 0\n" } + "intr 0\nctxt 0\nbtime 1700000000\nprocesses 1000\nprocs_running 1\nprocs_blocked 0\n",
            "vmstat" to "nr_free_pages 100000\n",
        )) if (!runCatching { File("/proc/$name").inputStream().use { it.read() } >= 0 }.getOrDefault(false)) out["/proc/$name"] = File(made, name).apply { if (!isFile || name == "uptime") writeText(text) }
        return out
    }

    /**
     * Ends the command and everything it started. PRoot does that itself on SIGABRT (not SIGQUIT: Java and
     * Android block it in every program they start; SIGTERM it ignores). Killing PRoot outright would
     * leave its programs running, so any still there afterwards are ended one by one.
     */
    private suspend fun stop(p: Process, run: File) {
        end(run)
        if (!p.isAlive) return
        val pid = Regex("""pid=(\d+)""").find(p.toString())?.groupValues?.get(1)?.toIntOrNull()
        val started = pid?.let(::tracedBy).orEmpty()
        if (pid != null) runCatching { signal(pid, SIGABRT) }
        var waited = 0
        while (p.isAlive && waited < 1_500) { delay(30); waited += 30 }
        val late = pid?.let(::tracedBy).orEmpty()
        if (p.isAlive) p.destroyForcibly()
        for (one in started + late) if (inBox(one)) runCatching { signal(one, SIGKILL) }
        runCatching { p.inputStream.close() }
        runCatching { p.errorStream.close() }
    }

    /** Ends all that was started in a run of the faster engine. Nothing stands over its programs, but each is told where the run's own folder is. */
    private suspend fun end(run: File) {
        for (n in 1..50) {
            val left = if (fast != null) startedIn(run) else emptySet()
            if (left.isEmpty()) return
            for (one in left) runCatching { signal(one, SIGKILL) }
            delay(20)
        }
    }

    private fun startedIn(run: File): Set<Int> {
        val mark = "$AFTER=${run.canonicalPath}"
        return File("/proc").list().orEmpty().mapNotNull(String::toIntOrNull).filterTo(HashSet()) { one -> runCatching { mark in File("/proc/$one/environ").readBytes().toString(Charsets.ISO_8859_1) }.getOrDefault(false) }
    }

    /** This machine's programs that no PRoot runs any more. */
    private fun left(): Set<Int> = tracedBy(0).filterTo(HashSet(), ::inBox)

    /** The programs PRoot (process [pid]) is running: it traces each of them. */
    private fun tracedBy(pid: Int): Set<Int> = File("/proc").list().orEmpty().mapNotNull(String::toIntOrNull).filterTo(HashSet()) { one ->
        runCatching { File("/proc/$one/status").useLines { l -> l.any { it.startsWith("TracerPid:") && it.substringAfter(':').trim() == "$pid" } } }.getOrDefault(false)
    }

    /** Whether a process still runs one of this machine's programs (its number could belong to another by now). */
    private fun inBox(pid: Int) = runCatching { File("/proc/$pid/maps").useLines { l -> l.any { root.path in it } } }.getOrDefault(false)

    private fun read(from: InputStream, onOutput: (String) -> Unit) {
        val r = from.reader() // UTF-8, whole characters even when a read ends inside one
        val buf = CharArray(8 * 1024)
        try {
            while (true) {
                val n = r.read(buf)
                if (n < 0) return
                if (n > 0) onOutput(String(buf, 0, n))
            }
        } catch (_: java.io.IOException) { /* stopped: its output ends here */ }
    }

    companion object {
        /** Among the typed keys, alone: the terminal is this many lines and columns now. */
        internal val SIZE = Regex("\u001b\\[8;(\\d{1,3});(\\d{1,3})t")
        const val WORK = "/work"
        /** Where the phone's own files are in it, open or not ([phoneFiles]). */
        const val PHONE = "/mnt/phone"
        private const val AFTER = "/run/pv"
        /** How a shell says a program was ended from outside (128 + SIGKILL). */
        const val KILLED = 137
        private const val SIGABRT = 6
        private const val SIGKILL = 9
        /** Raise when what [prepare] writes changes, so phones set the machine up again. */
        private const val LAYOUT = 2
        /** What the app's versions before 25 December 2026 wrote for this same system: the size of its file, packed as it was then. */
        private val EARLIER = Regex("\\d+-$LAYOUT")
        /** In a home folder, what was built for the system it is in. */
        private val BUILT = setOf(".cache", ".local", ".npm", ".cargo", ".rustup")
        private val BASE_ENV = linkedMapOf(
            "HOME" to "/root", "USER" to "root", "SHELL" to "/bin/bash", "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/root/.local/bin:$TOOLS",
            "TERM" to "xterm-256color", "LANG" to "C.UTF-8", "TMPDIR" to "/tmp", "GIT_TERMINAL_PROMPT" to "0", "PAGER" to "cat", "GIT_PAGER" to "cat", "APT_PAGER" to "cat",
            "PIP_DISABLE_PIP_VERSION_CHECK" to "1", "PIP_ROOT_USER_ACTION" to "ignore", "DEBIAN_FRONTEND" to "noninteractive", "BROWSER" to "open", "PV_OPEN" to "$TOOLS/.open",
        )
        /** The app's own files in it (resources/linux; pv_capture.py is the app's Python's too). */
        private val OWN = listOf("get", "gh", "open", "cell.py", "pv_capture.py", "pv_lacking.py")
        /** What runs a note's cell ([PhoneMachine.cell]). */
        internal const val CELL = "/usr/local/lib/pervestiga/cell.py"
        internal const val CELL_JOB = "/run/cell"
        internal const val CELL_OUT = "/run/cell-out"
        /** The self-installing commands, after everything else on PATH. */
        private const val TOOLS = "/usr/local/lib/pervestiga/bin"
        private const val HERE = "usr/local/lib/pervestiga"
        private fun part(name: String) = LinuxBox::class.java.getResourceAsStream("/linux/$name")!!.use { it.reader().readText() }

        /** Android's: the programs in the app's native library folder. */
        fun android(libDir: File, home: File, signal: (Int, Int) -> Unit, names: () -> List<String> = { emptyList() }, /** Where the phone's own files are. */ files: File? = null, git: (own: Boolean) -> String? = { null }, notes: File? = null) = LinuxBox(
            proot = File(libDir, "libproot.so"),
            prootEnv = buildMap {
                put("LD_LIBRARY_PATH", libDir.path)
                put("PROOT_LOADER", File(libDir, "libproot-loader.so").path)
                File(libDir, "libproot-loader32.so").takeIf { it.isFile }?.let { put("PROOT_LOADER_32", it.path) }
                // There Android refuses links, programs and file locks: PRoot gives them (proot/phone_files.c).
                files?.let { put("PROOT_PHONE_FILES", it.path) }
            },
            // Android doesn't let an app make hard links (git and dpkg do): made as links instead.
            prootArgs = listOf("--link2symlink", "--kill-on-exit"),
            image = File(libDir, "liblinux.so"), home = home, signal = signal, names = names, git = git, notes = notes,
            fast = Fast(File(libDir, "libpvroot-launch.so"), File(libDir, "libpvroot.so")).takeIf { it.library.isFile }, files = files,
        )
    }
}

/** Deletes a folder without following links in it (deleteRecursively would go through one to a folder elsewhere). */
fun File.deleteRecursivelyNoFollow() {
    val p = toPath()
    if (!java.nio.file.Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    java.nio.file.Files.walkFileTree(p, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
        private fun open(dir: java.nio.file.Path) = dir.toFile().let { it.setReadable(true, true) and it.setWritable(true, true) and it.setExecutable(true, true) }
        override fun preVisitDirectory(dir: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) = java.nio.file.FileVisitResult.CONTINUE.also { open(dir) }
        // A folder that can't be looked into (a program made it so) fails before preVisitDirectory: opened, then gone through again.
        override fun visitFileFailed(file: java.nio.file.Path, exc: java.io.IOException): java.nio.file.FileVisitResult {
            val locked = exc is java.nio.file.AccessDeniedException && java.nio.file.Files.isDirectory(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) && !java.nio.file.Files.isReadable(file)
            if (!locked || !open(file)) throw exc
            file.toFile().deleteRecursivelyNoFollow()
            return java.nio.file.FileVisitResult.CONTINUE
        }
        override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) = java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.delete(file) }
        override fun postVisitDirectory(dir: java.nio.file.Path, exc: java.io.IOException?) = java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.delete(dir) }
    })
}
