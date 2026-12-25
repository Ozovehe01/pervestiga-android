package app.pervestiga.engine

import app.pervestiga.core.SHARED_FILE
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Brings the files with several names in [places] to [store]. PRoot has such a file as ".l2s.NAME0001.0002", a link
 * ".l2s.NAME0001" to it that also says how many names there are, and each name a link to that one. Versions before
 * 26 December 2026 kept the first two beside the first name, so they went when its folder did, and names in another
 * of the [places] led nowhere. Stopped at any point nothing is lost, and the next time does the rest.
 */
internal fun gatherShared(places: List<File>, store: File) {
    val names = mutableListOf<Path>(); val middles = mutableListOf<Path>(); val files = mutableListOf<Path>()
    val here = store.canonicalFile.toPath()
    for (place in places) if (place.isDirectory) Files.walkFileTree(place.canonicalFile.toPath(), object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) = if (dir == here) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
        override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
        override fun postVisitDirectory(dir: Path, exc: IOException?) = FileVisitResult.CONTINUE
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val name = "${file.fileName}"
            if (attrs.isSymbolicLink) when {
                MIDDLE.matches(name) -> middles.add(file)
                MIDDLE.matches(target(file)) -> names.add(file)
            } else if (attrs.isRegularFile && FILE.matches(name)) files.add(file)
            return FileVisitResult.CONTINUE
        }
    })
    if (files.isEmpty() && middles.isEmpty()) return
    Files.createDirectories(here)
    val beside = middles.groupBy { "${it.fileName}" }
    for (file in files) runCatching {
        val name = "${file.fileName}"; val middle = name.substringBeforeLast('.')
        if (Files.isRegularFile(here.resolve(middle))) return@runCatching
        val count = beside[middle]?.firstOrNull { it.parent == file.parent }?.let { countIn("${Files.readSymbolicLink(it)}") } ?: name.substringAfterLast('.').toInt()
        val to = here.resolve("$middle.${"%04d".format(java.util.Locale.ROOT, count)}")
        link(here.resolve(middle), to)
        Files.move(file, to, StandardCopyOption.ATOMIC_MOVE)
    }
    fun there(middle: String) = Files.isRegularFile(here.resolve(middle))
    for (at in names) runCatching {
        val middle = "${Files.readSymbolicLink(at).fileName}"
        if (there(middle)) link(at, here.resolve(middle))
    }
    for (at in middles) if (there("${at.fileName}")) runCatching { Files.delete(at) }
}

/** The name of what the link [at] leads to; empty when it can't be read. */
private fun target(at: Path) = runCatching { "${Files.readSymbolicLink(at).fileName}" }.getOrDefault("")

private val MIDDLE = Regex(Regex.escape(SHARED_FILE) + ".*\\d{4}")
private val FILE = Regex(Regex.escape(SHARED_FILE) + ".*\\d{4}\\.\\d{4,9}")

/** How many names a file has, as the link to it says it between folder and name: "/." is a one and "/" a nought, the last first. Null: only the file's own name says it. */
private fun countIn(to: String): Int? {
    var left = to.substringBeforeLast('/'); var count = 0; var bit = 1
    while (true) {
        if (left.endsWith("/")) left = left.dropLast(1) else if (left.endsWith("/.")) { left = left.dropLast(2); count += bit } else break
        bit *= 2
    }
    return count.takeIf { bit > 1 }
}

/** A link at [at] in one step: never a moment without it. */
private fun link(at: Path, to: Path) {
    val next = at.resolveSibling(".pv-link")
    Files.deleteIfExists(next)
    Files.createSymbolicLink(next, to)
    Files.move(next, at, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
