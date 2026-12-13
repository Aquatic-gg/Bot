package gg.aquatic.bot.punishment

import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.reconcile.AccessBlock
import gg.aquatic.bot.reconcile.DesiredRoles
import gg.aquatic.bot.reconcile.RoleState
import gg.aquatic.bot.reconcile.SubuserGrant
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** The cascade rule: which punishment withholds which roles from the holder and from the subusers the holder shares with. */
class CascadeRulesTest {
    private val now = Instant.parse("2026-06-01T12:00:00Z")
    private val holder = 1L
    private val subuser = 2L
    private val community = 3L

    // The holder has a license of product 10 (license 1) and of product 11 (license 2), both shared with the subuser.
    private fun state(blocks: List<AccessBlock>) =
        RoleState(
            products = mapOf(10L to 100L, 11L to 110L),
            licenses = listOf(
                License(1, 10, holder, LicenseSource.MANUAL, LicenseStatus.ACTIVE, null, false),
                License(2, 11, holder, LicenseSource.MANUAL, LicenseStatus.ACTIVE, null, false),
                License(3, 10, community, LicenseSource.MANUAL, LicenseStatus.ACTIVE, null, false),
            ),
            grants = listOf(SubuserGrant(1, subuser), SubuserGrant(2, subuser), SubuserGrant(3, subuser)),
            blocks = blocks,
            subuserRoles = mapOf(10L to 101L, 11L to 111L),
        )

    private fun roles(user: Long, type: PunishmentType, target: Long, product: Long?) =
        DesiredRoles.desired(user, state(listOfNotNull(type.block(target, product))), now, null)

    @Test
    fun `a type that does not withhold access changes nobody's roles, for any scope`() {
        val baseline = mapOf(holder to setOf(100L, 110L), subuser to setOf(101L, 111L), community to setOf(100L))
        for (type in PunishmentType.entries.filter { !it.withholdsAccess }) {
            for (product in listOf(null, 10L, 11L)) {
                for ((user, expected) in baseline) {
                    assertEquals(expected, roles(user, type, holder, product), "$type on the holder, product $product, user $user")
                }
            }
        }
    }

    @Test
    fun `a suspension or blacklist of the holder withholds the holder's access and that of the subusers of those licenses only`() {
        for (type in listOf(PunishmentType.LICENSE_SUSPEND, PunishmentType.BLACKLIST)) {
            val rows = listOf(
                // scope -> holder roles, subuser roles (the subuser also shares the community license 3 of product 10, which is not the holder's)
                null to Pair(emptySet<Long>(), setOf(101L)),
                10L to Pair(setOf(110L), setOf(101L, 111L)),
                11L to Pair(setOf(100L), setOf(101L)),
            )
            for ((product, expected) in rows) {
                assertEquals(expected.first, roles(holder, type, holder, product), "$type holder, product $product")
                assertEquals(expected.second, roles(subuser, type, holder, product), "$type subuser, product $product")
            }
        }
    }

    @Test
    fun `a community license the holder does not own is never withheld by the holder's punishment`() {
        for (type in listOf(PunishmentType.LICENSE_SUSPEND, PunishmentType.BLACKLIST)) {
            assertEquals(setOf(100L), roles(community, type, holder, null), "$type")
        }
    }

    @Test
    fun `a punishment of a subuser withholds only that subuser's access, not the holder's`() {
        for (type in listOf(PunishmentType.LICENSE_SUSPEND, PunishmentType.BLACKLIST)) {
            assertEquals(emptySet(), roles(subuser, type, subuser, null), "$type subuser")
            assertEquals(setOf(100L, 110L), roles(holder, type, subuser, null), "$type holder")
        }
    }

    @Test
    fun `only suspension and blacklist withhold access`() {
        assertEquals(
            setOf(PunishmentType.LICENSE_SUSPEND, PunishmentType.BLACKLIST),
            PunishmentType.entries.filter { it.withholdsAccess }.toSet(),
        )
    }
}
