package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTest {
    private fun kinds(code: String, lang: String) = highlight(code, lang).map { code.substring(it.start, it.end) to it.kind }

    @Test fun python() {
        val got = kinds("def f(x):  # note\n    return \"s # not\" + 12", "python")
        assertEquals(
            listOf("def" to TokenKind.Keyword, "f" to TokenKind.Type, "# note" to TokenKind.Comment, "return" to TokenKind.Keyword, "\"s # not\"" to TokenKind.Str, "12" to TokenKind.Number),
            got,
        )
    }

    @Test fun whatIsCalledIsAFunctionAndAnFStringIsAString() {
        assertEquals(
            listOf("print" to TokenKind.Type, "f" to TokenKind.Str, "\"{x}\"" to TokenKind.Str, "if" to TokenKind.Keyword, "score" to TokenKind.Type),
            kinds("print(f\"{x}\") if (score(x))", "python"),
        )
        assertTrue(kinds("if(x) f(x);", "c").containsAll(listOf("if" to TokenKind.Keyword, "f" to TokenKind.Type)))
    }

    @Test fun cBlockCommentsAndStrings() {
        val got = kinds("/* a */ int n = 1; printf(\"x\");", "c")
        assertEquals(TokenKind.Comment, got[0].second)
        assertTrue(got.contains("\"x\"" to TokenKind.Str))
        assertTrue(got.contains("int" to TokenKind.Keyword))
    }

    @Test fun tokensNeverOverlapAndPlainTextIsPlain() {
        val code = "x = 'unterminated\nfor i in range(10): print(i)"
        val toks = highlight(code, "python")
        toks.zipWithNext().forEach { (a, b) -> assertTrue(a.end <= b.start) }
        assertEquals(emptyList<Token>(), highlight("anything 1 2", "text"))
    }
}
