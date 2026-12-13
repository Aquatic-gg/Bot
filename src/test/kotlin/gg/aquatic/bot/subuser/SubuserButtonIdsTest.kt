package gg.aquatic.bot.subuser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubuserButtonIdsTest {
    @Test
    fun `the ids a button carries parse back to the action and the grant`() {
        assertEquals("accept" to 42L, SubuserButtonIds.parse(SubuserButtonIds.accept(42L).removePrefix("subuser:")))
        assertEquals("decline" to 7L, SubuserButtonIds.parse(SubuserButtonIds.decline(7L).removePrefix("subuser:")))
        assertEquals("subuser:accept:42", SubuserButtonIds.accept(42L))
    }

    @Test
    fun `anything but a known action and a positive number is refused`() {
        listOf(
            "", "accept", "accept:", ":5", "accept:0", "accept:-1", "accept:+5", "accept:5:6", "accept: 5", "accept:5 ",
            "accept:0x10", "accept:1e3", "remove:5", "ACCEPT:5", "accept:9999999999999999999", "accept:1234567890123456789",
            "accept:٥", "decline:abc",
        ).forEach { assertNull(SubuserButtonIds.parse(it), "'$it' must be refused") }
    }
}
