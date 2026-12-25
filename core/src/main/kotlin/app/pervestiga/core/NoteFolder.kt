package app.pervestiga.core

/** A folder or file name that every file system takes: no separators or reserved characters, not empty, not too long. */
fun safeName(s: String, fallback: String): String =
    // A question is asked without its mark, not with a dash for it.
    s.trim { it.isWhitespace() || it in NOT_IN_NAMES || it < ' ' }.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "-").replace(Regex("\\s+"), " ").trim().trim('.').take(80).trimEnd(' ', '.').ifEmpty { fallback }
        // Windows keeps these for its devices, with any ending.
        .let { if (Regex("(?i)(con|prn|aux|nul|com\\d|lpt\\d)(\\..*)?").matches(it)) "${it.substringBefore('.')}_${it.substring(it.substringBefore('.').length)}" else it }

private const val NOT_IN_NAMES = "\\/:*?\"<>|"

/** The folder of the notes: in the phone's Documents, or in the user's own folder on a computer. */
const val NOTES_FOLDER = "Pervestiga"
