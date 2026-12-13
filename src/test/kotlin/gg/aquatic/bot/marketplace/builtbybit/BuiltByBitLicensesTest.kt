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
        val license = read("""{"content_id":42,"buyer_id":7,"permanent":true,"active":true}""")

        assertEquals(PurchaseState.Active(null), license?.state)
        assertNull(license?.toPurchase(5L)?.expiresAt)
    }

    @Test
    fun `a permanent license that turned inactive is not a sighting`() {
        assertEquals(PurchaseState.Absent, read("""{"content_id":42,"buyer_id":7,"permanent":true,"active":false}""")?.state)
    }

    @Test
    fun `an end date in milliseconds is rejected instead of read as the year 55000`() {
        assertNull(read("""{"content_id":42,"buyer_id":7,"permanent":false,"end_date":1767225600000}"""))
    }

    @Test
    fun `a license with a missing or mistyped field is rejected whole`() {
        assertNull(read("""{"content_id":42,"buyer_id":7,"permanent":false}"""))
        assertNull(read("""{"content_id":42,"buyer_id":7,"permanent":true}"""))
        assertNull(read("""{"content_id":"42","buyer_id":7,"permanent":true,"active":true}"""))
        assertNull(read("""{"content_id":42,"buyer_id":0,"permanent":true,"active":true}"""))
        assertNull(read("""[]"""))
    }
}
