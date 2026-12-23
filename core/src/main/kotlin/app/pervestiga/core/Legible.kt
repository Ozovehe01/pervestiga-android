package app.pervestiga.core

// Text a program coloured for another ground (black on a bar that is not white here, pale grey on a light theme)
// is brought away from the ground it is on, only as far as it can be read. Colours are 0xRRGGBB (the web's
// lib/run/legible.ts).

private const val LEAST = 4.5
private fun light(c: Int): Double {
    fun part(v: Int) = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
    return 0.2126 * part(c shr 16 and 255) + 0.7152 * part(c shr 8 and 255) + 0.0722 * part(c and 255)
}
private fun apart(a: Int, b: Int) = (maxOf(light(a), light(b)) + 0.05) / (minOf(light(a), light(b)) + 0.05)
private fun mixed(a: Int, b: Int, tenths: Int) = listOf(16, 8, 0).fold(0) { c, at -> c or (((a shr at and 255) * (10 - tenths) + (b shr at and 255) * tenths) / 10 shl at) }

/** The colour to write in; the same one when it reads already, or when it is the ground's own, which is meant not to show. */
fun legible(ink: Int, ground: Int): Int {
    if (ink == ground || apart(ink, ground) >= LEAST) return ink
    val away = if (apart(0xffffff, ground) >= apart(0, ground)) 0xffffff else 0
    for (t in 1 until 10) mixed(ink, away, t).let { if (apart(it, ground) >= LEAST) return it }
    return away
}

/** Signs that hardly any phone's fonts have, or only as pictures (play, record, a corner), as the nearest the terminal's own font has. */
private val SIGNS = mapOf('\u23f4' to '\u25c0', '\u23f5' to '\u25b6', '\u23f6' to '\u25b2', '\u23f7' to '\u25bc', '\u23f8' to '\u2016', '\u23f9' to '\u25a0', '\u23fa' to '\u25cf', '\u23bf' to '\u2514')
fun signs(text: String): String = if (text.none { it in SIGNS }) text else buildString { text.forEach { append(SIGNS[it] ?: it) } }

private val DRAWN = Regex("[\\s\u2500-\u259f\u2800-\u28ff\ue0a0-\ue0d7]*")
/** Lines, blocks and arrows a program draws with: their colour is the picture's, not text to be read. */
fun drawn(text: String) = DRAWN.matches(text)
