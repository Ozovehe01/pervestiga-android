package app.pervestiga.core

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

// The Assistant's file tools on a machine whose files are at hand (the phone's own, the user's computer): a text
// file read by pages, written whole, or changed in one place. [asked] is the path as it was given, for what is
// said of it; [named] the one the machine calls it by.

private const val MAX_FILE = 8L * 1024 * 1024
private const val PAGE = 9_000
private const val SHOWN = 12_000

private fun load(asked: String, f: File): String {
    if (f.isDirectory) throw FriendlyException("$asked is a folder: list it in the shell.")
    if (!f.isFile) {
        val near = f.parentFile?.list().orEmpty().firstOrNull { it.equals(f.name, true) || it.substringBeforeLast('.') == f.name.substringBeforeLast('.') }
        throw FriendlyException("There is no $asked." + if (near != null) " Did you mean $near?" else "")
    }
    if (f.length() > MAX_FILE) throw FriendlyException("$asked is too large to read whole (${f.length() / 1_048_576} MB): read the part you need in the shell.")
    val raw = f.readBytes()
    if (raw.take(8_000).any { it == 0.toByte() }) throw FriendlyException("$asked isn’t text.")
    val text = String(raw)
    if (!text.toByteArray().contentEquals(raw)) throw FriendlyException("$asked isn’t UTF-8 text: read or convert it in the shell.")
    return text
}

/** Whole or not at all. */
private fun save(f: File, text: String) {
    f.parentFile?.mkdirs()
    val exec = f.isFile && f.canExecute()
    val part = File(f.path + ".pv-part")
    try {
        part.writeText(text)
        if (exec) part.setExecutable(true)
        putInPlace(part, f)
    } finally { part.delete() }
}

fun readPage(named: String, asked: String, f: File, line: Int?): MachineText {
    val lines = load(asked, f).split("\n").let { if (it.last().isEmpty()) it.dropLast(1) else it }
    val first = (line ?: 1).coerceAtLeast(1)
    if (first > lines.size) return MachineText(if (lines.isEmpty()) "The file is empty." else "The file has ${lines.size} lines.", lines.size, named)
    val out = mutableListOf<String>()
    var room = PAGE
    var n = first
    while (n <= lines.size) {
        val s = lines[n - 1].removeSuffix("\r")
        val row = "$n\t${s.take(1_500)}${if (s.length > 1_500) "…" else ""}"
        room -= row.length + 1
        if (room < 0 && out.isNotEmpty()) break
        out += row
        n++
    }
    if (n <= lines.size) out += "… ${lines.size - n + 1} more lines: read again from line $n."
    return MachineText(out.joinToString("\n"), lines.size, named)
}

fun writeWhole(named: String, asked: String, f: File, text: String): MachineWrote {
    if (f.isDirectory) throw FriendlyException("$asked is a folder.")
    val made = !f.exists()
    val before = if (made) "" else try { load(asked, f) } catch (_: FriendlyException) { "" }
    save(f, text)
    return MachineWrote(named, made, before.take(SHOWN), text.take(SHOWN), text.count { it == '\n' } + if (text.isNotEmpty() && !text.endsWith("\n")) 1 else 0)
}

fun editPart(named: String, asked: String, f: File, find: String, replace: String, all: Boolean): MachineEdited {
    val t = load(asked, f)
    val crlf = "\r\n" in t && "\r\n" !in find
    val body = if (crlf) t.replace("\r\n", "\n") else t
    val n = if (find.isEmpty()) 0 else body.split(find).size - 1
    if (n == 0) {
        val close = if (find.isBlank()) -1 else body.split("\n").indexOfFirst { it.trim() == find.trim().substringBefore('\n').trim() }
        throw FriendlyException("That text isn’t in $asked, so nothing changed." + if (close >= 0) " Line ${close + 1} is close: check the spaces, and read the file again." else " Read the file again and copy the text exactly, without line numbers.")
    }
    if (n > 1 && !all) throw FriendlyException("That text is in $asked $n times, so nothing changed. Give more of the lines around it, or set all to change every one.")
    val new = body.replace(find, replace)
    save(f, if (crlf) new.replace("\n", "\r\n") else new)
    val at = body.substring(0, body.indexOf(find)).count { it == '\n' }
    val span = maxOf(find.count { it == '\n' }, replace.count { it == '\n' }) + 4
    fun around(s: String) = s.split("\n").drop((at - 3).coerceAtLeast(0)).take(at + span - (at - 3).coerceAtLeast(0)).joinToString("\n").take(SHOWN)
    return MachineEdited(named, n, at + 1, around(body), around(new))
}

/** Where [f] really is, every link on the way followed, also one to a place that isn't there. (On Windows a file's canonical path leaves links as they are.) */
fun real(f: File, links: Int = 40): File {
    val whole = f.absoluteFile.toPath().normalize()
    val there = generateSequence(whole) { it.parent }.firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) } ?: return whole.toFile()
    val real = runCatching { there.toRealPath().toFile() }.getOrElse {
        if (links > 0 && Files.isSymbolicLink(there)) real(there.resolveSibling(Files.readSymbolicLink(there)).toFile(), links - 1) else there.toFile()
    }
    return if (there == whole) real else File(real, there.relativize(whole).toString())
}

/** How the names begin that PRoot gives a file with more than one name (LinuxBox): Android has no such files. */
const val SHARED_FILE = ".l2s."

/** Whether [f] is a link someone made. In the phone's Linux each name of a file with several is a link as well, to where PRoot keeps it: that is the file itself. */
fun isLink(f: File): Boolean = f.toPath().let { p -> Files.isSymbolicLink(p) && !Files.readSymbolicLink(p).fileName?.toString().orEmpty().startsWith(SHARED_FILE) }

/** A folder that leads somewhere else without being a link as such (a Windows junction). A folder kept online looks alike, and is where it says. */
fun isJunction(f: File): Boolean = runCatching {
    Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).let { it.isOther && it.isDirectory } &&
        f.toPath().toRealPath() != f.absoluteFile.parentFile.toPath().toRealPath().resolve(f.name)
}.getOrDefault(false)

/**
 * [part] becomes [to], whatever file was there: whoever looks, and a phone that dies meanwhile, has the old one or the
 * new one. (Java's own REPLACE_EXISTING alone takes the old one away first.)
 */
fun putInPlace(part: File, to: File) {
    try {
        Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) { // on another storage: brought beside it first
        val near = File(to.path + ".part")
        try {
            Files.copy(part.toPath(), near.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            Files.move(near.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { near.delete() }
        part.delete()
    } catch (_: IOException) { Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING) } // an empty folder is in its place
}
