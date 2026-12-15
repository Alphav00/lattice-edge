package dev.lattice.edge.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    private fun spans(s: String) = Markdown.parseInline(s)
    private fun plain(s: String) = spans(s).joinToString("") { it.text }

    /** Drops only the characters that can be markup, plus whitespace; everything else must survive. */
    private fun strip(s: String) = s.filter { it !in MARKERS && !it.isWhitespace() }

    private companion object {
        const val MARKERS = "*_~`#>|-[]()\\"
    }

    /** Everything a reader would see, in order, with block markers reduced to what carries letters or digits. */
    private fun visible(blocks: List<Block>): String = buildString {
        for (b in blocks) when (b) {
            is Block.Paragraph -> append(vs(b.spans))
            is Block.Heading -> append(vs(b.spans))
            is Block.ListItem -> {
                if (b.number != null) append("${b.number}.")
                append(vs(b.spans))
            }
            is Block.Quote -> append(visible(b.blocks))
            is Block.CodeBlock -> { append(b.language ?: ""); append(b.text) }
            is Block.Table -> for (r in listOf(b.header) + b.rows) for (c in r) append(vs(c))
            is Block.Chart -> append(b.spec.labels.joinToString(""))
            Block.Rule -> {}
        }
    }

    /** Span text, with a link's address appended once per run of spans that share it. */
    private fun vs(spans: List<Span>) = buildString {
        var prev: String? = null
        for (sp in spans) {
            append(sp.text)
            if (sp.url != null && sp.url != prev) append(sp.url)
            prev = sp.url
        }
    }

    @Test fun plainParagraph() {
        assertEquals(listOf(Block.Paragraph(listOf(Span("hello world")))), Markdown.parse("hello world"))
    }

    @Test fun boldItalicStrikeCode() {
        assertEquals(listOf(Span("a "), Span("b", bold = true), Span(" c")), spans("a **b** c"))
        assertEquals(listOf(Span("a "), Span("b", italic = true), Span(" c")), spans("a *b* c"))
        assertEquals(listOf(Span("a "), Span("b", italic = true), Span(" c")), spans("a _b_ c"))
        assertEquals(listOf(Span("b", bold = true, italic = true)), spans("***b***"))
        assertEquals(listOf(Span("a "), Span("b", strike = true)), spans("a ~~b~~"))
        assertEquals(listOf(Span("run "), Span("ls -la", code = true), Span(" now")), spans("run `ls -la` now"))
    }

    @Test fun headings() {
        assertEquals(listOf(Block.Heading(1, listOf(Span("T")))), Markdown.parse("# T"))
        assertEquals(listOf(Block.Heading(3, listOf(Span("T")))), Markdown.parse("### T ###"))
        assertEquals(listOf(Block.Paragraph(listOf(Span("#tag")))), Markdown.parse("#tag"))
        assertEquals(listOf(Block.Paragraph(listOf(Span("####### x")))), Markdown.parse("####### x"))
    }

    @Test fun lists() {
        val b = Markdown.parse("- one\n  - nested\n- two\n\n1. first\n2. second\n10) tenth")
        assertEquals(
            listOf(
                Block.ListItem(0, null, listOf(Span("one"))),
                Block.ListItem(1, null, listOf(Span("nested"))),
                Block.ListItem(0, null, listOf(Span("two"))),
                Block.ListItem(0, 1, listOf(Span("first"))),
                Block.ListItem(0, 2, listOf(Span("second"))),
                Block.ListItem(0, 10, listOf(Span("tenth"))),
            ),
            b,
        )
    }

    @Test fun nestedDepthWithFourSpaceIndent() {
        val b = Markdown.parse("* a\n    * b\n        * c\n* d")
        assertEquals(listOf(0, 1, 2, 0), b.map { (it as Block.ListItem).depth })
    }

    @Test fun boldInsideListItem() {
        val b = Markdown.parse("- **Note:** keep it") .single() as Block.ListItem
        assertEquals(listOf(Span("Note:", bold = true), Span(" keep it")), b.spans)
    }

    @Test fun listItemContinuationLine() {
        val b = Markdown.parse("- one\n  more\n- two")
        assertEquals(Block.ListItem(0, null, listOf(Span("one\nmore"))), b[0])
        assertEquals(2, b.size)
    }

    @Test fun quote() {
        val b = Markdown.parse("> quoted **bold**\n> second\n\nafter")
        val q = b[0] as Block.Quote
        assertEquals(listOf(Block.Paragraph(listOf(Span("quoted "), Span("bold", bold = true), Span("\nsecond")))), q.blocks)
        assertTrue(b[1] is Block.Paragraph)
    }

    @Test fun rule() {
        assertEquals(listOf(Block.Rule), Markdown.parse("---"))
        assertEquals(listOf(Block.Rule), Markdown.parse("* * *"))
        assertEquals(listOf(Block.Rule), Markdown.parse("___"))
    }

    @Test fun fencedCode() {
        val b = Markdown.parse("before\n```kotlin\nval a = **1**\n\n  x\n```\nafter")
        assertEquals(Block.CodeBlock("kotlin", "val a = **1**\n\n  x", true), b[1])
        assertEquals(3, b.size)
    }

    @Test fun unclosedFenceIsOpenCodeBlock() {
        val b = Markdown.parse("```py\nprint(1)\nmore")
        assertEquals(listOf(Block.CodeBlock("py", "print(1)\nmore", false)), b)
        assertEquals(listOf(Block.CodeBlock(null, "", false)), Markdown.parse("```"))
    }

    @Test fun tildeFence() {
        assertEquals(listOf(Block.CodeBlock(null, "a", true)), Markdown.parse("~~~\na\n~~~"))
    }

    private fun cell(s: String) = listOf(Span(s))

    @Test fun tableBecomesTable() {
        val b = Markdown.parse("| a | b |\n|:--|--:|\n| 1 | 2 |\n| 3 |")
        assertEquals(
            listOf(Block.Table(listOf(cell("a"), cell("b")), listOf(listOf(cell("1"), cell("2")), listOf(cell("3"), emptyList())), listOf(Align.START, Align.END))),
            b,
        )
    }

    @Test fun tableWithoutOuterPipesAndCenterAlign() {
        val t = Markdown.parse("a | b\n:-:|---\nx | y").single() as Block.Table
        assertEquals(listOf(Align.CENTER, Align.START), t.align)
        assertEquals(cell("y"), t.rows[0][1])
    }

    @Test fun tableEscapedPipeStaysInCell() {
        val t = Markdown.parse("| a | b |\n|---|---|\n| x \\| y | z |").single() as Block.Table
        assertEquals(cell("x | y"), t.rows[0][0])
    }

    @Test fun tableInlineMarkupInCells() {
        val t = Markdown.parse("| a |\n|---|\n| **b** |").single() as Block.Table
        assertEquals(listOf(Span("b", bold = true)), t.rows[0][0])
    }

    @Test fun tableColumnMismatchStaysRawCode() {
        val src = "| a | b |\n|---|\n| 1 | 2 |"
        assertEquals(listOf(Block.CodeBlock(null, src, true)), Markdown.parse(src))
    }

    @Test fun tableRowWithTooManyCellsStaysRawCode() {
        val src = "| a |\n|---|\n| 1 | 2 |"
        assertEquals(listOf(Block.CodeBlock(null, src, true)), Markdown.parse(src))
    }

    @Test fun tableRowWithEmptyExtraCellStaysTable() {
        val t = Markdown.parse("| a | b |\n|---|---|\n| 1 | 2 | |").single() as Block.Table
        assertEquals(cell("2"), t.rows[0][1])
    }

    @Test fun tableBadSeparatorStaysRawCode() {
        val src = "| a | b |\n|-| |\n| 1 | 2 |"
        assertTrue(Markdown.parse(src).single() is Block.CodeBlock)
    }

    @Test fun tableTooWideOrTooLongStaysRawCode() {
        val wide = (1..13).joinToString("|", "|", "|") { "h$it" } + "\n" + (1..13).joinToString("|", "|", "|") { "---" }
        assertTrue(Markdown.parse(wide).single() is Block.CodeBlock)
        val long = "|a|\n|-|\n" + (1..201).joinToString("\n") { "|$it|" }
        assertTrue(Markdown.parse(long).single() is Block.CodeBlock)
        val ok = "|a|\n|-|\n" + (1..200).joinToString("\n") { "|$it|" }
        assertTrue(Markdown.parse(ok).single() is Block.Table)
    }

    @Test fun tableEndsAtBlankLineAndTextFollows() {
        val b = Markdown.parse("| a |\n|---|\n| 1 |\n\nafter")
        assertEquals(2, b.size)
        assertTrue(b[0] is Block.Table)
        assertTrue(b[1] is Block.Paragraph)
    }

    @Test fun tableCsvQuotesCommasQuotesAndNewlines() {
        val t = Markdown.parse("| name | note |\n|---|---|\n| a,b | say \"hi\" |\n| c | d |").single() as Block.Table
        assertEquals("name,note\r\n\"a,b\",\"say \"\"hi\"\"\"\r\nc,d", t.toCsv())
    }

    @Test fun streamedTablePrefixesNeverLoseText() {
        for (src in listOf(
            "| a | b |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |\n",
            "| n | v |\n|---|---|\n| x \\| y | z |\n| only |\n| 5 | 6 | |\n",
        )) for (end in 1..src.length) {
            val cut = src.substring(0, end)
            val stable = Markdown.stableLength(cut)
            val blocks = Markdown.withPlainTail(Markdown.parse(cut.substring(0, stable)), cut.substring(stable))
            val want = cut.filter { it.isLetterOrDigit() }
            val got = visible(blocks).filter { it.isLetterOrDigit() }
            assertEquals("changed text at $end of $src", want, got)
        }
    }

    @Test fun codeInsideBoldStaysLiteral() {
        assertEquals(
            listOf(Span("see "), Span("x ", bold = true), Span("a*b**c", code = true), Span(" y", bold = true)),
            spans("see **x `a*b**c` y**"),
        )
    }

    @Test fun boldInsideItalic() {
        assertEquals(
            listOf(Span("a ", italic = true), Span("b", bold = true, italic = true), Span(" c", italic = true)),
            spans("*a **b** c*"),
        )
    }

    @Test fun links() {
        assertEquals(
            listOf(Span("go "), Span("site", url = "https://a.example/x"), Span(".")),
            spans("go [site](https://a.example/x)."),
        )
        assertEquals(
            listOf(Span("bold link", bold = true, url = "http://a.b")),
            spans("[**bold link**](http://a.b)"),
        )
    }

    @Test fun urlWithParentheses() {
        val s = spans("[wiki](https://en.wikipedia.org/wiki/Foo_(bar)) done")
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", s[0].url)
        assertEquals(" done", s[1].text)
    }

    @Test fun linkWithTitle() {
        val s = spans("[a](https://x.y \"t\") z")
        assertEquals("https://x.y", s[0].url)
        assertEquals(" z", s[1].text)
    }

    @Test fun dangerousSchemesAreNotLinks() {
        for (u in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///etc/passwd", "data:text/html,x", "mailto:a@b.c", "/relative", "HTTPS", "https://")) {
            val src = "[click]($u)"
            assertTrue(src, spans(src).all { it.url == null })
            assertEquals(src, src, plain(src))
        }
        assertEquals("https://x.y", spans("[a](HTTPS://x.y)")[0].url)
    }

    @Test fun aBackslashInAUrlIsNotALink() {
        // Browsers treat '\\' as '/', so the real host would be evil.com.
        for (src in listOf("[a](https://evil.com\\.good.com)", "[a](https://good.com/\\x)")) {
            assertTrue(src, spans(src).all { it.url == null })
        }
    }

    @Test fun imagesStayPlainText() {
        val src = "see ![chart](https://x.y/c.png) here"
        assertTrue(spans(src).all { it.url == null })
        assertEquals(src, plain(src))
        assertEquals("https://x.y", spans("a [b](https://x.y)").first { it.url != null }.url)
    }

    @Test fun halfWrittenLinkStaysLiteral() {
        for (src in listOf("[text", "[text]", "[text](", "[text](https://exa", "[text](https://exa \"t\"")) {
            assertEquals(src, plain(src))
            assertTrue(spans(src).all { it.url == null })
        }
    }

    @Test fun multiplicationAndGlobsStayLiteral() {
        for (src in listOf("2 * 3 * 4", "find *.kt files", "a * b", "rm *.tmp and *.bak", "x ** y ** z")) {
            assertEquals(listOf(Span(src)), spans(src))
        }
    }

    @Test fun underscoresInsideWordsStayLiteral() {
        for (src in listOf("snake_case_name", "use my_var_1 and other_var_2", "a_b_c")) {
            assertEquals(listOf(Span(src)), spans(src))
        }
    }

    @Test fun unclosedMarkersStayLiteral() {
        for (src in listOf("a **b", "a *b", "a `b", "a ~~b", "**", "`", "***", "a _b")) {
            assertEquals(listOf(Span(src)), spans(src))
        }
    }

    @Test fun escapes() {
        assertEquals(listOf(Span("*a* b")), spans("\\*a\\* b"))
        assertEquals(listOf(Span("C:\\Users")), spans("C:\\Users"))
    }

    @Test fun crlfAndTabs() {
        val b = Markdown.parse("# T\r\n\r\n- a\r\n\t- b\r\ntext")
        assertEquals(Block.Heading(1, listOf(Span("T"))), b[0])
        assertEquals(1, (b[2] as Block.ListItem).depth)
        assertTrue(b[3] is Block.Paragraph)
    }

    @Test fun emptyAndBlank() {
        assertEquals(emptyList<Block>(), Markdown.parse(""))
        assertEquals(emptyList<Block>(), Markdown.parse("  \n\t\n"))
    }

    @Test fun pathologicalInputsDoNotThrowAndAreFast() {
        val inputs = listOf(
            "*".repeat(100_000), "_".repeat(100_000), "~".repeat(100_000), "`".repeat(100_000),
            "* ".repeat(50_000), "*a ".repeat(50_000), "**a ".repeat(30_000), "_a ".repeat(50_000),
            "[".repeat(100_000), "]".repeat(100_000), "[a](".repeat(30_000), "[[[a]](".repeat(20_000),
            "[a](" + "(".repeat(100_000), "```\n".repeat(20_000), "```".repeat(30_000), "~~~".repeat(30_000),
            "> ".repeat(50_000), ">\n".repeat(50_000), "- ".repeat(50_000), "#".repeat(100_000),
            "x".repeat(1_000_000), "a\r".repeat(50_000), "\t".repeat(50_000), "|\n".repeat(50_000),
            "| a |\n|---|\n".repeat(20_000), "`a*".repeat(30_000), "*`".repeat(50_000), "\\".repeat(100_000),
            "1. ".repeat(50_000), "*a **b *c **d ".repeat(10_000), "\u0000\uD800\uDFFF", "\n".repeat(100_000),
        )
        for (s in inputs) {
            val t0 = System.nanoTime()
            Markdown.parse(s)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("input of ${s.length} chars starting ${s.take(12)} took $ms ms", ms < 3_000)
        }
    }

    @Test fun repeatedUnclosedLinkOpenersAreLinear() {
        for (unit in listOf("[a](", "[a](x \"", "[a](x      ")) {
            val s = unit.repeat(1_000_000 / unit.length * 4)
            val t0 = System.nanoTime()
            Markdown.parse(s)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("${s.length} chars of '$unit' took $ms ms", ms < 10_000)
        }
    }

    @Test fun userinfoAndOddCharactersAreNotLinks() {
        for (u in listOf("http://x@y", "https://good.com@evil.com/p", "https://a.b/\u202Eevil", "https://exa\u200Bmple.com", "https://a.b/\u00e9", "https://a b", "https://@")) {
            val src = "[a]($u)"
            assertTrue(src, spans(src).all { it.url == null })
            assertEquals(src, plain(src))
        }
        assertEquals("https://a.b/p?q=a@b", spans("[a](https://a.b/p?q=a@b)")[0].url)
    }

    @Test fun schemeIsLowercasedHostCaseKept() {
        assertEquals("https://Example.COM/Path", spans("[a](HtTpS://Example.COM/Path)")[0].url)
        assertEquals("http://x.y", spans("[a](HTTP://x.y)")[0].url)
    }

    @Test fun loneHeadingMarkersStayVisibleLiterals() {
        for (src in listOf("#", "##", "###### ", "# ", "# ##")) {
            assertEquals(src, Block.Paragraph(listOf(Span(src.trimEnd()))), Markdown.parse(src).single())
        }
        assertEquals(Block.Heading(2, listOf(Span("x"))), Markdown.parse("## x").single())
        assertEquals(Block.Heading(1, listOf(Span("hello"))), Markdown.parse("# hello").single())
    }

    @Test fun listDepthIsCappedAtFive() {
        val src = (0..9).joinToString("\n") { " ".repeat(it * 2) + "- item$it" }
        val depths = Markdown.parse(src).map { (it as Block.ListItem).depth }
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 5, 5, 5, 5), depths)
    }

    @Test fun exactOutputAtMarkerBoundaries() {
        assertEquals(listOf(Span("see **bol")), spans("see **bol"))
        assertEquals(listOf(Span("see "), Span("bold", bold = true)), spans("see **bold**"))
        assertEquals(listOf(Span("see **bold*")), spans("see **bold*"))
        assertEquals(listOf(Span("[l](https://x.y")), spans("[l](https://x.y"))
        assertEquals(listOf(Span("l", url = "https://x.y")), spans("[l](https://x.y)"))
        assertEquals(listOf(Block.CodeBlock("kotlin", "", false)), Markdown.parse("```kotlin"))
        assertEquals(listOf(Block.Paragraph(listOf(Span("``")))), Markdown.parse("``"))
    }

    private val sample = """
        # Title with **bold**

        Intro with *italic*, `code`, ~~gone~~ and a [link](https://example.com/a_(b)) here.
        Second line of the paragraph.

        - first item with **bold**
          - nested `x`
        - second

        1. alpha
        2. beta

        > quote line
        > more

        ---

        | h1 | h2 |
        |----|----|
        | a  | b  |

        ```kotlin
        val x = 2 * 3
        println("**hi**")
        ```

        2 * 3 * 4 and *.kt and snake_case_name end.
    """.trimIndent()

    @Test fun everyPrefixOfSampleParsesAndKeepsAllText() {
        assertTrue(sample.length >= 300)
        for (len in 0..sample.length) {
            val prefix = sample.substring(0, len)
            val blocks = Markdown.parse(prefix)
            assertEquals("prefix $len", strip(prefix), strip(visible(blocks)))
        }
    }

    @Test fun everyPrefixOfSampleWithCrlfParses() {
        val crlf = sample.replace("\n", "\r\n")
        for (len in 0..crlf.length) {
            val prefix = crlf.substring(0, len)
            assertEquals("prefix $len", strip(prefix), strip(visible(Markdown.parse(prefix))))
        }
    }

    @Test fun stalePrefixPlusTailShowsExactlyWhatArrived() {
        for (l in 0..sample.length) {
            val arrived = sample.substring(0, l)
            for (k in listOf(l, l / 2, l / 3, l - 1, 0)) {
                if (k < 0) continue
                val prefix = sample.substring(0, Markdown.stableLength(sample.substring(0, k)))
                val blocks = Markdown.withPlainTail(Markdown.parse(prefix), arrived.substring(prefix.length))
                assertEquals("arrived $l parsed $k", strip(arrived), strip(visible(blocks)))
            }
        }
    }

    @Test fun tailJoinsLastParagraphAndOpenFence() {
        val p = Markdown.parse("Hello\n")
        assertEquals(listOf(Block.Paragraph(listOf(Span("Hello"), Span("\nwor")))), Markdown.withPlainTail(p, "wor"))
        val f = Markdown.parse("```kt\nval a\n")
        assertEquals(listOf(Block.CodeBlock("kt", "val a\nval b", false)), Markdown.withPlainTail(f, "val b"))
        assertEquals(listOf(Block.Paragraph(listOf(Span("abc")))), Markdown.withPlainTail(emptyList(), "abc"))
        assertEquals(p, Markdown.withPlainTail(p, ""))
        assertEquals(0, Markdown.stableLength("no newline"))
        assertEquals(6, Markdown.stableLength("Hello\nwor"))
    }

    @Test fun streamingOpenMarkerFlipsOnlyWhenClosed() {
        assertEquals("a **b", plain("a **b"))
        assertEquals(listOf(Span("a "), Span("b", bold = true)), spans("a **b**"))
        assertEquals(listOf(Span("a `b")), spans("a `b"))
        assertFalse(spans("a `b`").all { !it.code })
        assertNull(spans("[x](https://exa").firstNotNullOfOrNull { it.url })
    }

    @Test
    fun plainInlineDropsMarkupForTitles() {
        assertEquals("Edge orientation.", Markdown.plainInline("**Edge orientation.**"))
        assertEquals("a b c", Markdown.plainInline("*a* `b` ~~c~~"))
        assertEquals("No markup", Markdown.plainInline("No markup"))
    }
}
