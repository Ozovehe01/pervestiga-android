package app.pervestiga.core

import kotlinx.serialization.Serializable

// GitHub as the workspace's machines use it (the web's lib/ai/github.ts, word for word): how git is told
// to reach it, and the commands that save a folder there. git never holds the user's key: it asks a gate
// that adds it (engine GitGate.kt for the phone's Linux, the web's /api/git for the cloud's machine), and the
// gate lets a push through only to a repository the user said yes to.

private val PART = Regex("^(?!\\.{1,2}$)[A-Za-z0-9_.-]{1,100}$")

/** "owner/name" from however it is written (a link, with .git); null when it isn't a repository. */
fun repoName(text: String): String? {
    val t = text.trim().replaceFirst(Regex("^(?:https?://(?:www\\.)?github\\.com/|git@github\\.com:|ssh://git@github\\.com/|github\\.com/)", RegexOption.IGNORE_CASE), "").trimEnd('/').replace(Regex("\\.git$", RegexOption.IGNORE_CASE), "")
    val parts = t.split("/")
    return t.takeIf { parts.size == 2 && parts.all(PART::matches) }
}

/** A name GitHub takes, from a folder's or a note's: "My Thesis (final)" is "My-Thesis-final". */
fun repoSlug(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKD).replace(Regex("[\u0300-\u036f]"), "").replace(Regex("[^A-Za-z0-9_.-]+"), "-")
        .replace(Regex("^[-.]+|[-.]+$"), "").replace(Regex("-?\\.git$", RegexOption.IGNORE_CASE), "").take(80).ifEmpty { "my-project" }

/** What git asks the gate for. [writes]: a push. */
data class GitAsk(val repo: String, val to: String, val writes: Boolean)

/** null when it is nothing git asks. */
fun gitAsk(method: String, path: String, service: String?): GitAsk? {
    val m = Regex("^/?([^/]+/[^/]+)/(info/refs|git-upload-pack|git-receive-pack)$").find(path) ?: return null
    val repo = repoName(m.groupValues[1]) ?: return null
    val what = m.groupValues[2]
    val refs = what == "info/refs"
    if (if (refs) method != "GET" || (service != "git-upload-pack" && service != "git-receive-pack") else method != "POST") return null
    return GitAsk(repo, "https://github.com/$repo.git/$what${if (refs) "?service=$service" else ""}", (if (refs) service else what) == "git-receive-pack")
}

private val API_HOSTS = listOf("api.github.com", "uploads.github.com")

/** Where gh's question goes (resources/linux/gh puts the host first); null when it isn't one for GitHub. */
fun gitHubAsk(path: String): String? = path.trimStart('/').let { p -> p.takeIf { it.substringBefore('/') in API_HOSTS }?.let { "https://$it" } }

/** Whether a question put to GitHub's GraphQL can only read. What can't be told apart isn't taken for one. */
fun onlyReads(query: String): Boolean {
    var i = 0
    var depth = 0
    var start = true // a definition starts here
    var any = false
    while (i < query.length) {
        val c = query[i]
        when {
            c == '#' -> { while (i < query.length && query[i] != '\n' && query[i] != '\r') i++; continue }
            query.startsWith("\"\"\"", i) -> {
                i += 3
                while (i < query.length && !query.startsWith("\"\"\"", i)) i += if (query.startsWith("\\\"\"\"", i)) 4 else 1
                i += 3; continue
            }
            c == '"' -> { i++; while (i < query.length && query[i] != '"') i += if (query[i] == '\\') 2 else 1 }
            c == '{' || c == '(' || c == '[' -> { if (depth == 0 && start) { if (c != '{') return false; any = true; start = false }; depth++ }
            c == '}' || c == ')' || c == ']' -> { if (--depth < 0) return false; if (depth == 0 && c == '}') start = true }
            depth == 0 && start && (c.isLetter() || c == '_') -> {
                val from = i
                while (i < query.length && (query[i].isLetterOrDigit() || query[i] == '_')) i++
                if (query.substring(from, i) !in listOf("query", "fragment")) return false
                any = true; start = false; continue
            }
        }
        i++
    }
    return any && depth == 0
}

/** Said to the Assistant where gh would change something on GitHub. */
const val ONLY_READS = "Nothing was changed: with gh the Assistant only reads GitHub. It saves work there with save_to_github, or git push to a repository the user said yes to. Anything else the user runs in the terminal."
const val GITHUB_NOT_CONNECTED = "GitHub isn't connected yet. Connect it in Pervestiga to use it in every note, or run gh auth login to use it in this one. Then run the command again."

/** Said by git to whoever pushed where the user hasn't said yes. */
fun notAllowed(repo: String) = "Nothing was sent: the user hasn't said yet that Pervestiga may save to $repo. Tap GitHub in the Assistant and save there once; then git push works. (The Assistant asks with save_to_github.)"

/** Where the user types the code and allows Pervestiga into their repositories. */
const val GITHUB_DEVICE = "https://github.com/login/device"

/** The code GitHub's own program (gh) asks the user to type there, from what it has printed so far; null: not yet. */
fun gitHubCode(printed: String): String? = Regex("one-time code\\W+([A-Z0-9]{4}-[A-Z0-9]{4})\\b").find(plainOutput(printed))?.groupValues?.get(1)

/** gh's arguments that ask GitHub for the user's leave to read and write their repositories, workflows too. */
val GITHUB_ASK = listOf("auth", "login", "--hostname", "github.com", "--git-protocol", "https", "--web", "--insecure-storage", "--scopes", "repo,workflow")

data class GitUser(val login: String, val id: Long? = null)

/** git's settings on this phone's machine: github.com by way of the gate at [base], and the user's own name on commits once it is known. */
fun gitConfig(base: String, user: GitUser?): String {
    val at = "${base.trimEnd('/')}/"
    return (listOf("# Kept by Pervestiga.", "[init]", "\tdefaultBranch = main", "[safe]", "\tdirectory = *", "[advice]", "\tdetachedHead = false", "[url \"$at\"]") +
        listOf("https://github.com/", "git@github.com:", "ssh://git@github.com/").map { "\tinsteadOf = $it" } +
        (user?.let { listOf("[user]", "\tname = ${it.login}", "\temail = ${it.id?.let { n -> "$n+" }.orEmpty()}${it.login}@users.noreply.github.com") }.orEmpty())).joinToString("\n") + "\n"
}

private fun quote(s: String) = "'${s.replace("'", "'\\''")}'"

/** Goes to one of the folders connected on the phone. */
fun goTo(folder: String) = "cd ${quote("/work/$folder")}"

/** Never saved to GitHub: what tools rebuild, and files that hold passwords or keys. */
val NOT_SAVED = listOf("node_modules/", ".venv/", "venv/", "__pycache__/", ".cache/", ".next/", ".gradle/", ".ipynb_checkpoints/", ".DS_Store", "Thumbs.db", ".env", ".env.*", "!.env.example", "*.pem", "*.key", "*.p12", "*.keystore", "id_rsa*", "id_ed25519*")

/**
 * The commands that save [folder] ("": the note's own) to [repo], in the terminal where the user sees them.
 * New work goes on top of what is there: nothing on GitHub is ever written over, and a file only there is
 * brought in. [install]: the phone's Linux starts without git. [skip]: folders in it that are not part of
 * it, the user's connected ones seen in the note's.
 */
fun saveScript(folder: String, repo: String, message: String, install: Boolean = false, skip: List<String> = emptyList()): String = (
    listOf("cd ${if (folder.isEmpty()) "\"${D}PV_WORKDIR\"" else quote(folder)} || exit 1") +
        (if (install) listOf(INSTALL) else emptyList()) + listOf(
        // The folder's own repository, not one it happens to be inside.
        "[ -e .git ] || git init -q || exit 1",
        "git remote set-url origin https://github.com/$repo.git 2>/dev/null || git remote add origin https://github.com/$repo.git || exit 1",
        "mkdir -p .git/info",
        "printf '%s\\n' ${(NOT_SAVED + skip.map { "/${it.replace(Regex("[\\\\*?\\[\\]#! ]")) { m -> "\\" + m.value }}/" }).joinToString(" ", transform = ::quote)} > .git/info/exclude",
        // GitHub refuses a file over 100 MB, and the whole save with it.
        "find . -path ./.git -prune -o -type f -size +99999k -print | sed 's|^\\.||' | tee -a .git/info/exclude | sed 's|^/|Too large for GitHub, left out: |'",
        "branch=${D}(git ls-remote --symref origin HEAD | sed -n 's|^ref: refs/heads/\\(.*\\)[[:space:]]HEAD${D}|\\1|p')",
        "here=${D}(git symbolic-ref -q --short HEAD || echo main)",
        "if [ -n \"${D}branch\" ]; then",
        "  git fetch -q origin \"${D}branch\" || exit 1",
        "  if ! git rev-parse -q --verify HEAD >/dev/null; then",
        "    git symbolic-ref HEAD \"refs/heads/${D}branch\" && git update-ref \"refs/heads/${D}branch\" FETCH_HEAD && git reset -q && git ls-files -d -z | xargs -0 -r git checkout -q --",
        "    here=${D}branch",
        "  fi",
        "fi",
        "was=${D}(git rev-parse -q --verify HEAD)",
        "git add -A || exit 1",
        "git diff --cached --quiet && git rev-parse -q --verify HEAD >/dev/null || git commit -q -m ${quote(message)} || exit 1",
        "if [ -n \"${D}branch\" ] && [ \"${D}here\" = \"${D}branch\" ] && ! git merge-base --is-ancestor FETCH_HEAD HEAD; then",
        "  git merge -q --no-edit FETCH_HEAD || { git merge --abort 2>/dev/null; echo \"The same lines were changed on GitHub and here, so nothing was sent. Ask the Assistant to bring them together.\"; exit 1; }",
        "fi",
        // The cloud's way to GitHub takes about 4 MB at a time; the save is undone, so what is too large can be left out of the next.
        "if ! said=${D}(git push -q -u origin \"HEAD:refs/heads/${D}here\" 2>&1); then",
        "  echo \"${D}said\"",
        "  case \"${D}said\" in *\"HTTP 413\"*) if [ -n \"${D}was\" ]; then git reset -q --soft \"${D}was\"; else git update-ref -d HEAD; fi; echo \"There is more than 4 MB to send, too much for the cloud at once, so nothing was saved. Take large files out of the folder, or save it from the phone.\";; esac",
        "  exit 1",
        "fi",
        "git log --oneline -1",
        "echo \"Saved to github.com/$repo\"",
    )).joinToString("\n")

private const val D = "$"
private const val INSTALL = "git --version >/dev/null || exit 1"

// Said first in a command of these, so the terminal can show what it does and not how.
private val NAMED = Regex("^# (Save to GitHub|Open from GitHub): ([\\w.-]+/[\\w.-]+)\\n")
fun saveCommand(folder: String, repo: String, message: String, install: Boolean = false, skip: List<String> = emptyList()) = "# Save to GitHub: $repo\n${saveScript(folder, repo, message, install, skip)}"

/** Copies a repository into a folder of its own name and goes there. */
fun openCommand(repo: String, install: Boolean = false) =
    "# Open from GitHub: $repo\n${if (install) "$INSTALL\n" else ""}cd \"${D}PV_WORKDIR\" && git clone https://github.com/$repo.git && cd ${quote(repo.substringAfter('/'))} && ls"

/** A command as the terminal shows it. */
fun commandShown(command: String): String = NAMED.find(command)?.let { "${it.groupValues[1]}: ${it.groupValues[2]}" } ?: command

/** What the server says of the connection; never the key. [signIn]: connecting with one tap is set up there; without it, a token is pasted. */
@Serializable
data class GitHubStatus(val connected: Boolean = false, val login: String? = null, val repos: List<String> = emptyList(), val signIn: Boolean = false,
    /** GitHub's own page where the user picks the repositories Pervestiga may open; null when it may open all of theirs. */
    val choose: String? = null)

/** A repository made ready to be saved to. */
@Serializable
data class GitHubRepo(val repo: String, val url: String, val made: Boolean = false, val private: Boolean = true)
