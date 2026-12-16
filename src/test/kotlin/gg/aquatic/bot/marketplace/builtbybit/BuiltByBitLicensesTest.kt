package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.PurchaseState
import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BuiltByBitLicensesTest {
    private fun read(json: String) = BuiltByBitLicenses.read(Json.parseToJsonElement(json))

    @Test
    fun `a temporary license ends at its end date in seconds`() {
        val license = read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":false,"start_date":1735689600,"end_date":1767225600}""")

        assertEquals(PurchaseState.Active(Instant.ofEpochSecond(1767225600)), license?.state)
        assertEquals("42-7", license?.payment?.reference)
        assertEquals("7", license?.toPurchase(5L)?.buyerRef)
    }

    @Test
    fun `a permanent active license never expires`() {
        val license = read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":true,"active":true}""")

        assertEquals(PurchaseState.Active(null), license?.state)
        assertNull(license?.toPurchase(5L)?.expiresAt)
    }

    @Test
    fun `a permanent license that turned inactive is not a sighting`() {
        assertEquals(PurchaseState.Absent, read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":true,"active":false}""")?.state)
    }

    @Test
    fun `an end date in milliseconds is rejected instead of read as the year 55000`() {
        assertNull(read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":false,"end_date":1767225600000}"""))
    }

    @Test
    fun `a license with a missing or mistyped field is rejected whole`() {
        assertNull(read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":false}"""))
        assertNull(read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":true}"""))
        assertNull(read("""{"content_type":"resource","content_id":"42","buyer_id":7,"permanent":true,"active":true}"""))
        assertNull(read("""{"content_type":"resource","content_id":42,"buyer_id":0,"permanent":true,"active":true}"""))
        assertNull(read("""[]"""))
    }

    @Test
    fun `numeric flags preserve expiry and an inactive temporary license cannot grant access`() {
        val temporary = """{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":0,"active":true,"end_date":1767225600}"""
        assertEquals(PurchaseState.Active(Instant.ofEpochSecond(1767225600)), read(temporary)?.state)
        assertEquals(PurchaseState.Absent, read(temporary.replace("true", "0"))?.state)
        assertEquals(PurchaseState.Absent, read(temporary.replace("true", "false"))?.state)
        assertEquals(PurchaseState.Active(null), read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":1,"active":1}""")?.state)
    }

    @Test
    fun `a coerced flag cannot grant a license`() {
        for (invalid in listOf("2", "-1", "1.0", "\"0\"", "\"true\"", "null", "[]")) {
            assertNull(read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":$invalid,"active":true,"end_date":1767225600}"""))
            assertNull(read("""{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":0,"active":$invalid,"end_date":1767225600}"""))
        }
    }
}
