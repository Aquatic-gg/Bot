package gg.aquatic.bot.api.read

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ETagsTest {
    private val etag = ETags.strong("{}".toByteArray())

    @Test
    fun `the tag is a quoted base64url sha-256 of the body`() {
        // sha256("{}") = 44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a
        assertEquals("\"RBNvo1WzZ4oRRq0W9-hknpT7T8If536DEMBg9hyq_4o\"", etag)
        assertNotEquals(etag, ETags.strong("{ }".toByteArray()))
    }

    @Test
    fun `an exact, weak, listed or star validator matches`() {
        assertTrue(ETags.matches(etag, etag))
        assertTrue(ETags.matches("W/$etag", etag))
        assertTrue(ETags.matches("\"other\", W/$etag ,\"more\"", etag))
        assertTrue(ETags.matches("*", etag))
    }

    @Test
    fun `a missing or different validator does not match`() {
        assertFalse(ETags.matches(null, etag))
        assertFalse(ETags.matches("\"other\"", etag))
        assertFalse(ETags.matches("", etag))
        assertFalse(ETags.matches(etag.trim('"'), etag))
    }
}
