package app.pervestiga.engine

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.tukaani.xz.XZInputStream

/**
 * Unpacks a .tar.xz into [into]: files, folders, links and their permissions (ustar, with GNU and pax
 * long names). Nothing is written outside [into], whatever the archive's paths say: a path that climbs
 * out, or goes through a link the archive made, is refused.
 */
fun untar(archive: InputStream, into: File) {
    val root = into.canonicalFile.apply { mkdirs() }
    val input = XZInputStream(archive.buffered(64 * 1024)).buffered(64 * 1024)
    val head = ByteArray(512)
    var longName: String? = null
    var longLink: String? = null

    fun place(name: String): File? {
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        if (parts.any { it == ".." }) throw IOException("bad path in the archive: $name")
        val f = File(root, parts.joinToString("/"))
        val parent = f.parentFile!!
        parent.mkdirs()
        val real = parent.canonicalPath
        if (real != root.path && !real.startsWith(root.path + "/")) throw IOException("bad path in the archive: $name")
        return f
    }

    while (readFully(input, head)) {
        if (head.all { it.toInt() == 0 }) break
        val size = octal(head, 124, 12)
        val type = head[156].toInt().toChar()
        val prefix = if (text(head, 257, 5) == "ustar") text(head, 345, 155) else ""
        val name = longName ?: (if (prefix.isEmpty()) "" else "$prefix/") + text(head, 0, 100)
        val link = longLink ?: text(head, 157, 100)
        when (type) {
            'L' -> { longName = String(body(input, size)).trimEnd('\u0000'); continue }
            'K' -> { longLink = String(body(input, size)).trimEnd('\u0000'); continue }
            'x' -> {
                val pax = pax(body(input, size))
                pax["path"]?.let { longName = it }
                pax["linkpath"]?.let { longLink = it }
                continue
            }
            'g' -> { body(input, size); continue }
        }
        longName = null
        longLink = null
        val f = place(name)
        val mode = octal(head, 100, 8).toInt()
        when (type) {
            '5' -> f?.let { it.mkdirs(); chmod(it, mode or 0b111_000_000) } // the app must be able to go on writing in it
            '2' -> f?.let { Files.deleteIfExists(it.toPath()); Files.createSymbolicLink(it.toPath(), File(link).toPath()) }
            // A hard link: Android doesn't let an app make one, so the file is copied.
            '1' -> f?.let { place(link)?.copyTo(it, overwrite = true); chmod(it, mode or 0b110_000_000) }
            '0', '\u0000' -> {
                if (f == null) { body(input, size); continue }
                Files.deleteIfExists(f.toPath())
                f.outputStream().use { out -> copy(input, out, size) }
                skip(input, pad(size))
                chmod(f, mode or 0b110_000_000)
            }
            else -> body(input, size) // devices: Android's own /dev is used
        }
    }
}

private fun pad(size: Long) = (512 - size % 512) % 512
private fun text(b: ByteArray, at: Int, len: Int): String {
    var end = at
    while (end < at + len && b[end].toInt() != 0) end++
    return String(b, at, end - at)
}
private fun octal(b: ByteArray, at: Int, len: Int): Long = text(b, at, len).trim().ifEmpty { "0" }.toLong(8)

private fun readFully(input: InputStream, into: ByteArray): Boolean {
    var got = 0
    while (got < into.size) {
        val n = input.read(into, got, into.size - got)
        if (n < 0) { if (got == 0) return false else throw IOException("the archive is cut short") }
        got += n
    }
    return true
}

private fun copy(input: InputStream, out: java.io.OutputStream, size: Long) {
    val buf = ByteArray(64 * 1024)
    var left = size
    while (left > 0) {
        val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
        if (n < 0) throw IOException("the archive is cut short")
        out.write(buf, 0, n)
        left -= n
    }
}

private fun skip(input: InputStream, n: Long) { if (n > 0) readFully(input, ByteArray(n.toInt())) }

/** A small entry's bytes and its padding (long names, pax headers); nothing the archive needs is over 1 MB. */
private fun body(input: InputStream, size: Long): ByteArray {
    if (size > 1024 * 1024) throw IOException("the archive has an entry too large to be a name")
    return ByteArray(size.toInt()).also { if (size > 0) readFully(input, it); skip(input, pad(size)) }
}

private fun pax(b: ByteArray): Map<String, String> {
    val out = HashMap<String, String>()
    var at = 0
    while (at < b.size) {
        var sp = at
        while (sp < b.size && b[sp] != ' '.code.toByte()) sp++
        val len = String(b, at, sp - at).toIntOrNull() ?: break
        if (len <= 0 || at + len > b.size) break
        val line = String(b, sp + 1, at + len - sp - 2)
        val eq = line.indexOf('=')
        if (eq > 0) out[line.substring(0, eq)] = line.substring(eq + 1)
        at += len
    }
    return out
}

private fun chmod(f: File, mode: Int) {
    val s = buildString { for (i in 8 downTo 0) append(if (mode shr i and 1 == 1) "rwxrwxrwx"[8 - i] else '-') }
    Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString(s))
}
