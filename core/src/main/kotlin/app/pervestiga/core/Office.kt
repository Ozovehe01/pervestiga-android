package app.pervestiga.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Word, Excel and PowerPoint files as the Assistant works on them on the phone (PhoneFiles.kt). They
// are zips of XML, so their text is read, a Word document's text changed in place (its formatting and
// everything else in the file untouched), and a simple Word document made, with nothing but the JDK.

object Office {
    /** The most one file may unpack to: a small zip can hold gigabytes. */
    private const val MAX_UNPACKED = 64L * 1024 * 1024

    /** The text of a .docx (a paragraph a line), .xlsx (a row a line, tabs between cells) or .pptx. */
    fun text(ext: String, bytes: ByteArray): String = when (ext) {
        "docx" -> paragraphs(part(bytes, "word/document.xml")).joinToString("\n") { it.shown }
        "xlsx" -> sheets(bytes)
        "pptx" -> parts(bytes) { Regex("ppt/slides/slide\\d+\\.xml").matches(it) }.toList()
            .sortedBy { it.first.filter(Char::isDigit).toInt() }
            .joinToString("\n\n") { (name, xml) -> "Slide ${name.filter(Char::isDigit)}\n" + tagged(xml, "a:p").map { p -> tagged(p, "a:t").joinToString("") { unescape(it) } }.filter { it.isNotBlank() }.joinToString("\n") }
        else -> throw IllegalArgumentException(ext)
    }

    /** The document with [find] replaced where it stands, within one paragraph; null when it isn't in one. */
    fun replace(bytes: ByteArray, find: String, replace: String): ByteArray? {
        val xml = part(bytes, "word/document.xml")
        val p = paragraphs(xml).firstOrNull { find in it.plain } ?: return null
        val from = p.plain.indexOf(find)
        val to = from + find.length
        val out = StringBuilder()
        var at = 0 // in the XML
        var seen = 0 // in the paragraph's text
        var put = false
        for (r in p.runs) {
            val start = seen
            seen += r.text.length
            if (seen <= from || start >= to) continue
            val kept = r.text.substring(0, (from - start).coerceIn(0, r.text.length)) + (if (put) "" else replace) + r.text.substring((to - start).coerceIn(0, r.text.length))
            put = true
            out.append(xml, at, r.from).append("<w:t xml:space=\"preserve\">").append(escape(kept)).append("</w:t>")
            at = r.to
        }
        out.append(xml, at, xml.length)
        return rewrite(bytes, "word/document.xml", out.toString())
    }

    /** A Word document from simple Markdown: # headings, paragraphs, - lists, **bold**. */
    fun document(markdown: String): ByteArray {
        val body = markdown.trim('\n').split("\n").joinToString("") { line ->
            val h = Regex("^(#{1,6})\\s+(.*)$").find(line)
            val item = Regex("^(\\s*)[-*•]\\s+(.*)$").find(line)
            when {
                line.isBlank() -> "<w:p/>"
                h != null -> {
                    val size = listOf(36, 30, 26, 24, 24, 24)[h.groupValues[1].length - 1]
                    "<w:p><w:pPr><w:spacing w:before=\"240\" w:after=\"80\"/><w:outlineLvl w:val=\"${h.groupValues[1].length - 1}\"/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val=\"$size\"/></w:rPr><w:t xml:space=\"preserve\">${escape(h.groupValues[2].replace("**", ""))}</w:t></w:r></w:p>"
                }
                item != null -> "<w:p><w:pPr><w:ind w:left=\"${360 + 360 * (item.groupValues[1].length / 2)}\" w:hanging=\"240\"/></w:pPr>${runs("•  " + item.groupValues[2])}</w:p>"
                else -> "<w:p>${runs(line)}</w:p>"
            }
        }
        val head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        val rel = "http://schemas.openxmlformats.org/package/2006/relationships"
        return zip(listOf(
            "[Content_Types].xml" to "$head<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
            "_rels/.rels" to "$head<Relationships xmlns=\"$rel\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            "word/document.xml" to "$head<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body<w:sectPr/></w:body></w:document>",
        ).map { (n, x) -> n to x.toByteArray() })
    }

    private fun runs(text: String) = text.split("**").mapIndexed { i, s ->
        if (s.isEmpty()) "" else "<w:r>${if (i % 2 == 1) "<w:rPr><w:b/></w:rPr>" else ""}<w:t xml:space=\"preserve\">${escape(s)}</w:t></w:r>"
    }.joinToString("")

    // -------------------------------------------------------------- Word's paragraphs

    /** A piece of a paragraph's text, and where its whole <w:t> element is in the XML. */
    private class Run(val from: Int, val to: Int, val text: String)
    private class Paragraph(val runs: List<Run>, val shown: String) { val plain = runs.joinToString("") { it.text } }

    private fun paragraphs(xml: String): List<Paragraph> {
        val out = mutableListOf<Paragraph>()
        var at = 0
        while (true) {
            val open = open(xml, "w:p", at) ?: break
            if (open.empty) { out += Paragraph(emptyList(), ""); at = open.end; continue }
            // To its end, or to a paragraph inside it (a text box), which is read next.
            val close = xml.indexOf("</w:p>", open.end).let { if (it < 0) xml.length else it }
            val end = minOf(close, open(xml, "w:p", open.end)?.start ?: close)
            val runs = mutableListOf<Run>()
            val shown = StringBuilder()
            var i = open.end
            while (i < end) {
                val lt = xml.indexOf('<', i)
                if (lt < 0 || lt >= end) break
                val gt = xml.indexOf('>', lt).let { if (it < 0) end else it }
                val tag = xml.substring(lt + 1, gt).substringBefore(' ').trimEnd('/')
                i = gt + 1
                when (tag) {
                    "w:t" -> if (xml[gt - 1] != '/') {
                        val stop = xml.indexOf("</w:t>", i).let { if (it < 0) end else it }
                        val t = unescape(xml.substring(i, stop))
                        runs += Run(lt, stop + "</w:t>".length, t)
                        shown.append(t)
                        i = stop + "</w:t>".length
                    }
                    "w:tab" -> shown.append('\t')
                    "w:br", "w:cr" -> shown.append(' ')
                }
            }
            out += Paragraph(runs, shown.toString())
            at = end.coerceAtLeast(open.end)
        }
        return out
    }

    private class Open(val start: Int, val end: Int, val empty: Boolean)

    /** The next <tag> or <tag …> at or after [from]: where it starts and where its content does. */
    private fun open(xml: String, tag: String, from: Int): Open? {
        var i = xml.indexOf("<$tag", from)
        while (i >= 0) {
            val c = xml.getOrNull(i + tag.length + 1)
            if (c == '>' || c == ' ' || c == '/') {
                val gt = xml.indexOf('>', i)
                return if (gt < 0) null else Open(i, gt + 1, xml[gt - 1] == '/')
            }
            i = xml.indexOf("<$tag", i + 1)
        }
        return null
    }

    /** What is inside each <tag>…</tag>, in order. */
    private fun tagged(xml: String, tag: String): List<String> {
        val out = mutableListOf<String>()
        var at = 0
        while (true) {
            val o = open(xml, tag, at) ?: return out
            if (o.empty) { out += ""; at = o.end; continue }
            val stop = xml.indexOf("</$tag>", o.end)
            if (stop < 0) return out
            out += xml.substring(o.end, stop)
            at = stop
        }
    }

    // -------------------------------------------------------------- Excel's sheets

    private fun sheets(bytes: ByteArray): String {
        val all = parts(bytes) { it == "xl/sharedStrings.xml" || it == "xl/workbook.xml" || Regex("xl/worksheets/sheet\\d+\\.xml").matches(it) }.toMap()
        val shared = all["xl/sharedStrings.xml"]?.let { x -> tagged(x, "si").map { si -> tagged(si, "t").joinToString("") { unescape(it) } } }.orEmpty()
        val names = all["xl/workbook.xml"]?.let { x -> Regex("<sheet [^>]*name=\"([^\"]*)\"").findAll(x).map { unescape(it.groupValues[1]) }.toList() }.orEmpty()
        val sheets = all.filterKeys { it.startsWith("xl/worksheets/") }.toList().sortedBy { it.first.filter(Char::isDigit).toInt() }
        return sheets.withIndex().joinToString("\n\n") { (i, s) ->
            "Sheet: ${names.getOrNull(i) ?: (i + 1)}\n" + rows(s.second, shared).joinToString("\n")
        }
    }

    private fun rows(xml: String, shared: List<String>): List<String> = tagged(xml, "row").map { row ->
        val cells = sortedMapOf<Int, String>()
        var at = 0
        while (true) {
            val o = open(row, "c", at) ?: break
            val head = row.substring(o.start, o.end)
            val body = if (o.empty) "" else row.substring(o.end, row.indexOf("</c>", o.end).let { if (it < 0) row.length else it })
            at = o.end + body.length
            val ref = Regex("\\br=\"([A-Z]+)").find(head)?.groupValues?.get(1)
            val col = ref?.fold(0) { n, c -> n * 26 + (c - 'A' + 1) } ?: ((cells.keys.lastOrNull() ?: 0) + 1)
            val v = tagged(body, "v").firstOrNull()?.let(::unescape)
            cells[col] = when {
                "t=\"s\"" in head -> v?.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                "t=\"inlineStr\"" in head -> tagged(body, "t").joinToString("") { unescape(it) }
                else -> v.orEmpty()
            }
        }
        val last = (cells.keys.lastOrNull() ?: 0).coerceAtMost(200)
        (1..last).joinToString("\t") { cells[it].orEmpty().replace("\n", " ") }.trimEnd('\t')
    }

    // -------------------------------------------------------------- the zip

    private fun parts(bytes: ByteArray, want: (String) -> Boolean): Sequence<Pair<String, String>> = entries(bytes, want).map { it.first to String(it.second, Charsets.UTF_8) }.asSequence()

    private fun part(bytes: ByteArray, name: String): String = parts(bytes) { it == name }.firstOrNull()?.second ?: throw IllegalArgumentException("no $name")

    private fun entries(bytes: ByteArray, want: (String) -> Boolean = { true }): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || !want(e.name)) continue
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = zip.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > MAX_UNPACKED) throw IllegalArgumentException("too large unpacked")
                    buf.write(chunk, 0, n)
                }
                out += e.name to buf.toByteArray()
            }
        }
        return out
    }

    private fun rewrite(bytes: ByteArray, name: String, xml: String) = zip(entries(bytes).map { (n, b) -> n to if (n == name) xml.toByteArray() else b })

    private fun zip(files: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    private fun escape(s: String) = s.filter { it.code >= 32 || it == '\t' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescape(s: String) = if ('&' !in s) s else Regex("&(#x[0-9a-fA-F]+|#\\d+|lt|gt|quot|apos|amp);").replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "amp" -> "&"
            else -> (if (e[1] == 'x') e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
        }
    }
}
