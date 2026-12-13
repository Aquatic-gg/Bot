package gg.aquatic.bot.panel.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FormBodyTest {
    private val names = setOf("slug", "name", "reason")

    private fun parse(body: String) = FormBody.parse(body.toByteArray(), names)

    @Test
    fun `declared fields are decoded and others dropped`() {
        val parsed = parse("slug=my-plugin&name=Aquatic+%C3%A9&other=x&reason=")
        assertEquals(
            FormBody.Parsed.Fields(mapOf("slug" to "my-plugin", "name" to "Aquatic é", "reason" to "")),
            parsed,
        )
    }

    @Test
    fun `an empty body has no fields`() {
        assertEquals(FormBody.Parsed.Fields(emptyMap()), parse(""))
    }

    @Test
    fun `a repeated declared field is refused`() {
        assertEquals(FormBody.Parsed.Refused(FormBody.Refusal.MALFORMED), parse("name=a&name=b"))
        assertEquals(FormBody.Parsed.Fields(mapOf("name" to "a")), parse("name=a&other=1&other=2"))
    }

    @Test
    fun `a broken percent escape is refused`() {
        assertEquals(FormBody.Parsed.Refused(FormBody.Refusal.MALFORMED), parse("name=%zz"))
    }

    @Test
    fun `the body size boundary is 8 KiB`() {
        val prefix = "name="
        val fits = prefix + "a".repeat(FormBody.MAX_BYTES - prefix.length)
        assertEquals(FormBody.MAX_BYTES, fits.length)
        assertEquals(FormBody.Parsed.Fields(mapOf("name" to "a".repeat(FormBody.MAX_BYTES - prefix.length))), parse(fits))
        assertEquals(FormBody.Parsed.Refused(FormBody.Refusal.TOO_LARGE), parse(fits + "a"))
    }

    @Test
    fun `content type and declared length are checked before reading`() {
        val form = "application/x-www-form-urlencoded"
        assertNull(FormBody.refusal(form, 10L))
        assertNull(FormBody.refusal("Application/X-WWW-Form-Urlencoded; charset=UTF-8", null))
        assertEquals(FormBody.Refusal.NOT_A_FORM, FormBody.refusal(null, 10L))
        assertEquals(FormBody.Refusal.NOT_A_FORM, FormBody.refusal("application/json", 10L))
        assertEquals(FormBody.Refusal.NOT_A_FORM, FormBody.refusal("multipart/form-data; boundary=x", 10L))
        assertEquals(FormBody.Refusal.NOT_A_FORM, FormBody.refusal("$form; charset=iso-8859-1", 10L))
        assertEquals(FormBody.Refusal.TOO_LARGE, FormBody.refusal(form, FormBody.MAX_BYTES + 1L))
        assertNull(FormBody.refusal(form, FormBody.MAX_BYTES.toLong()))
    }

    @Test
    fun `refusals carry the http status`() {
        assertEquals(413, FormBody.Refusal.TOO_LARGE.status)
        assertEquals(415, FormBody.Refusal.NOT_A_FORM.status)
        assertEquals(400, FormBody.Refusal.MALFORMED.status)
    }
}
