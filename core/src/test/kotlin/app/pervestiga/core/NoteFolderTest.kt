package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** The names notes and projects have as folders. */
class NoteFolderTest {
    @Test fun namesEveryFileSystemTakes() {
        assertEquals("Project", safeName("  ...  ", "Project"))
        assertEquals("x-y", safeName("x\\y", "n"))
        assertEquals("Does it help", safeName("Does it help?", "n"))
        assertEquals("n", safeName(" ?? ", "n"))
        assertEquals(80, safeName("z".repeat(200), "n").length)
        assertEquals("z".repeat(78), safeName("z".repeat(78) + " . and more", "n")) // Windows drops what ends in a space or a dot
        assertEquals(listOf("AUX_", "con_.py", "com1_", "console", "auxiliary.md"), listOf("AUX", "con.py", "com1", "console", "auxiliary.md").map { safeName(it, "n") })
    }
}
