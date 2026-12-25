package dev.aidashboard

import dev.aidashboard.data.TokenKind
import dev.aidashboard.data.languageOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HighlightTest {
    private fun tokens(path: String, line: String) =
        languageOf(path)!!.tokens(line).map { it.kind to line.substring(it.start, it.end) }

    @Test
    fun `strings hide comment marks and keywords`() {
        assertEquals(
            listOf(
                TokenKind.Keyword to "val",
                TokenKind.Text to "\"https://x if\"",
                TokenKind.Number to "42",
                TokenKind.Comment to "// return",
            ),
            tokens("src/A.kt", "  val url = \"https://x if\" + 42 // return"),
        )
    }

    @Test
    fun `comment syntax depends on the language`() {
        assertEquals(listOf(TokenKind.Comment to "# x"), tokens("a.py", "a # x"))
        assertEquals(listOf(TokenKind.Keyword to "SELECT", TokenKind.Comment to "-- x"), tokens("a.sql", "SELECT -- x"))
        assertEquals(listOf(TokenKind.Keyword to "true"), tokens("a.json", "true // x"))
        assertEquals(listOf(TokenKind.Comment to " * doc"), tokens("a.java", " * doc"))
        assertNull(languageOf("README"))
    }

    @Test
    fun `long lines are left plain`() {
        assertEquals(emptyList<Any>(), tokens("a.js", "\"" + "x".repeat(100_000)))
    }
}
