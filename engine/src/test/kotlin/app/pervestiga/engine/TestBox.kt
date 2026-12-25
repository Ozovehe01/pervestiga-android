package app.pervestiga.engine

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.io.File

/**
 * The workspace's Linux on this machine, in [home]: with its own PRoot, or on an ARM computer with pvroot, the
 * phones' faster engine ([LinuxBox.Fast]), when it was built (scripts/build-pvroot.sh) and `-Dlinux.fast` asks for it.
 */
internal fun testBox(home: File, git: (own: Boolean) -> String? = { null }): LinuxBox {
    val image = File(System.getProperty("linux.image"))
    val proot = File(System.getProperty("linux.proot"))
    val fast = System.getProperty("linux.fast")?.let { LinuxBox.Fast(File(it, "libpvroot-launch.so"), File(it, "libpvroot.so")) }
    assumeTrue("needs scripts/fetch-linux.sh (and: host)", image.isFile && proot.canExecute())
    val box = LinuxBox(proot, emptyMap(), listOf("--kill-on-exit"), image, home, { pid, s -> ProcessBuilder("kill", "-$s", "$pid").start().waitFor() }, git = git, fast = fast)
    if (fast != null) { box.prepare(); assertTrue("pvroot doesn't work here: ${File(home, "engine").runCatching { readText() }}", box.quickly) }
    return box
}
