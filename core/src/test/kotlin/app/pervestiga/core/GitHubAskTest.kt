package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same words as the web's tests/github.test.ts. */
class GitHubAskTest {
    @Test fun whatOnlyReads() {
        for (q in listOf("{ viewer { login } }", "query { viewer { login } }", "query A(\$n: Int = 3, \$o: O = {a: 1}) @x { a(b: \"mutation {\") }\nfragment F on Repository { id }", "# mutation { x }\nquery{a}", "fragment F on R{id} query Q{...F}", "{ a(b: \"\"\"} mutation { \\\"\"\" } mutation { \"\"\") }"))
            assertTrue(q, onlyReads(q))
        for (q in listOf("mutation { a }", "query A { a } mutation B { b }", "subscription { a }", "", "#", "{ a } }", "{ a", "\uFEFFmutation{a}", ",,mutation{a}", "query A{a}#\nmutation B{b}", "query A{a}#\rmutation B{b}", "{a(b:\"\\\\\")} mutation {c}", "{a(b:\"\"\"x\"\"\")} mutation {c}", "extend type A{b:C}"))
            assertFalse(q, onlyReads(q))
    }

    @Test fun whereItGoes() {
        assertEquals("https://api.github.com/user?x=1", gitHubAsk("api.github.com/user?x=1"))
        assertEquals("https://uploads.github.com/repos/a/b/releases/1/assets", gitHubAsk("/uploads.github.com/repos/a/b/releases/1/assets"))
        for (p in listOf("github.com/a/b", "api.github.com.evil.org/x", "ada/notes.git/info/refs", "api.github.com@evil.org/", "")) assertEquals(null, gitHubAsk(p))
    }
}
