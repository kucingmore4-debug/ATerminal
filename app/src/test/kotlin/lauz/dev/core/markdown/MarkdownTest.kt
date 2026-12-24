package lauz.dev.core.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    @Test
    fun headingAndParagraph() {
        val blocks = Markdown.parse("# Title\n\nHello **world**")
        assertEquals(Markdown.Kind.HEADING, blocks[0].kind)
        assertEquals(1, blocks[0].level)
        assertEquals(Markdown.Kind.PARA, blocks[1].kind)
        val bold = blocks[1].segments.first { it.text == "world" }
        assertTrue(bold.style and Markdown.BOLD != 0)
    }

    @Test
    fun fencedCodeKeepsRawText() {
        val blocks = Markdown.parse("```kotlin\nval x = 1\n```")
        assertEquals(Markdown.Kind.CODE, blocks[0].kind)
        assertEquals("kotlin", blocks[0].lang)
        assertTrue(blocks[0].raw.contains("val x = 1"))
    }

    @Test
    fun inlineCodeAndLink() {
        val segments = Markdown.inline("run `ls` see [docs](https://example.com)", 0, null)
        val code = segments.first { it.text == "ls" }
        assertTrue(code.style and Markdown.CODE != 0)
        val link = segments.first { it.text == "docs" }
        assertEquals("https://example.com", link.link)
    }

    @Test
    fun plainTextStripsMarkup() {
        assertEquals("Hello world", Markdown.plainText("Hello **world**").trim())
    }

    @Test
    fun unfinishedStreamingTextDoesNotCrash() {
        val blocks = Markdown.parse("```\nnever closed **bold")
        assertTrue(blocks.isNotEmpty())
    }
}
