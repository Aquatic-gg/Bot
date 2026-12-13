package gg.aquatic.bot.faq

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FaqParserTest {
    private fun file(product: String = "general", question: String = "How?", answer: String = "Like this.") =
        "---\nproduct: $product\nquestion: $question\n---\n$answer\n"

    private fun parse(name: String = "how-to.md", text: String) = FaqParser.parse(name, text.toByteArray(Charsets.UTF_8))

    private fun assertInvalid(result: FaqParse, reasonPart: String) {
        val invalid = assertIs<FaqParse.Invalid>(result)
        assertTrue(reasonPart in invalid.reason, "reason \"${invalid.reason}\" should mention \"$reasonPart\"")
    }

    @Test
    fun `reads a valid entry`() {
        val valid = assertIs<FaqParse.Valid>(parse(text = file(product = "crates", question = "Why?", answer = "Line one.\n\nLine two.")))
        assertEquals(FaqEntry("how-to", "crates", "Why?", "Line one.\n\nLine two."), valid.entry)
    }

    @Test
    fun `a BOM and CRLF read the same as plain LF`() {
        val plain = parse(text = file(answer = "a\nb"))
        val windows = FaqParser.parse("how-to.md", ("﻿" + file(answer = "a\nb").replace("\n", "\r\n")).toByteArray(Charsets.UTF_8))
        assertIs<FaqParse.Valid>(windows)
        assertEquals(plain, windows)
    }

    @Test
    fun `rejects each broken rule and names it`() {
        assertInvalid(parse(text = "just text"), "front matter")
        assertInvalid(parse(text = "---\nproduct: general\nquestion: Q\nno close"), "not closed")
        assertInvalid(parse(text = "---\nquestion: Q\n---\nA"), "missing front matter key \"product\"")
        assertInvalid(parse(text = "---\nproduct: general\n---\nA"), "missing front matter key \"question\"")
        assertInvalid(parse(text = "---\nproduct: general\nproduct: general\nquestion: Q\n---\nA"), "duplicate")
        assertInvalid(parse(text = "---\nproduct: general\nquestion: Q\ntitle: T\n---\nA"), "unknown front matter key")
        assertInvalid(parse(name = "Bad_Id.md", text = file()), "id")
        assertInvalid(parse(name = "ab.md", text = file()), "id")
        assertInvalid(parse(name = "..md", text = file()), "id")
        assertInvalid(parse(name = "how-to.txt", text = file()), ".md")
        assertInvalid(parse(text = file(product = "Crates!")), "product")
        assertInvalid(parse(text = file(question = "q".repeat(101))), "question must be 1 to 100")
        assertInvalid(parse(text = file(question = "")), "question must be 1 to 100")
        assertInvalid(parse(text = file(question = "a\tb")), "control")
        assertInvalid(parse(text = file(answer = "  ")), "answer is empty")
        assertInvalid(parse(text = file(answer = "a".repeat(1701))), "1700")
        assertInvalid(parse(text = file(answer = "ping @everyone")), "@everyone")
        assertInvalid(parse(text = file(answer = "ping @HERE")), "@everyone")
        assertInvalid(parse(text = file(answer = "ping <@&1>")), "<@")
        assertInvalid(parse(text = file(question = "who <@123>?")), "<@")
    }

    @Test
    fun `limits are inclusive`() {
        assertIs<FaqParse.Valid>(parse(text = file(question = "q".repeat(100), answer = "a".repeat(1700))))
    }

    @Test
    fun `rejects malformed UTF-8`() {
        val bytes = "---\nproduct: general\nquestion: Q\n---\n".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28)
        assertInvalid(FaqParser.parse("how-to.md", bytes), "UTF-8")
    }
}
