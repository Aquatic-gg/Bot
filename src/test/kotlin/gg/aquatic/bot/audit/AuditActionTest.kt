package gg.aquatic.bot.audit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AuditActionTest {
    private val eighty = "product." + "a".repeat(72)

    @Test
    fun `dotted lower-case verbs are accepted`() {
        for (value in listOf("product.create", "license.set_status", "product.listing_set", "a.b.c", eighty)) {
            assertEquals(value, AuditAction(value).value)
        }
    }

    @Test
    fun `malformed actions are refused`() {
        val eightyOne = eighty + "a"
        for (value in listOf("", "product", "product.", ".create", "Product.create", "product.Create", "product.create2", "product create", eightyOne)) {
            assertFailsWith<IllegalArgumentException>("action '$value'") { AuditAction(value) }
        }
    }
}
