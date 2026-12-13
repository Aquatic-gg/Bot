package gg.aquatic.bot.reconcile

import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class DesiredRolesTest {
    private val now = Instant.parse("2026-06-01T12:00:00Z")
    private val customer = 900L
    private val holder = 1L
    private val subuser = 2L

    // product 10 -> role 100, product 11 -> role 110, product 12 has no role, product 13 shares role 100
    private val products = mapOf(10L to 100L, 11L to 110L, 12L to null, 13L to 100L)

    // product 10 gives its subusers role 101, product 11 has no subuser role
    private val subuserRoleOf = mapOf(10L to 101L)

    private fun license(
        id: Long = 1,
        product: Long = 10,
        owner: Long = holder,
        status: LicenseStatus = LicenseStatus.ACTIVE,
        expiresAt: Instant? = null,
        suspended: Boolean = false,
    ) = License(id, product, owner, LicenseSource.MANUAL, status, expiresAt, suspended)

    private fun desired(
        user: Long,
        licenses: List<License>,
        grants: List<SubuserGrant> = emptyList(),
        blocks: List<AccessBlock> = emptyList(),
        customerRole: Long? = customer,
        at: Instant = now,
        grace: Map<Long, Duration> = emptyMap(),
        subuserRoles: Map<Long, Long> = subuserRoleOf,
    ) = DesiredRoles.desired(user, RoleState(products, licenses, grants, blocks, grace = grace, subuserRoles = subuserRoles), at, customerRole)

    @Test
    fun `holder gets the product role and the customer role only while the license grants`() {
        val rows = listOf(
            "active" to (license() to setOf(100L, customer)),
            "no expiry date" to (license(expiresAt = null) to setOf(100L, customer)),
            "expires one second from now" to (license(expiresAt = now.plusSeconds(1)) to setOf(100L, customer)),
            "expires exactly now" to (license(expiresAt = now) to emptySet()),
            "expired" to (license(expiresAt = now.minusSeconds(1)) to emptySet()),
            "revoked" to (license(status = LicenseStatus.REVOKED) to emptySet()),
            "refunded" to (license(status = LicenseStatus.REFUNDED) to emptySet()),
            "staff suspended" to (license(suspended = true) to emptySet()),
            "product without a role still makes a customer" to (license(product = 12) to setOf(customer)),
            "product unknown to the state still makes a customer" to (license(product = 99) to setOf(customer)),
        )
        for ((name, row) in rows) {
            assertEquals(row.second, desired(holder, listOf(row.first)), name)
        }
    }

    @Test
    fun `no customer role configured grants only product roles`() {
        assertEquals(setOf(100L), desired(holder, listOf(license()), customerRole = null))
        assertEquals(emptySet(), desired(holder, listOf(license(product = 12)), customerRole = null))
    }

    @Test
    fun `a user without licenses desires nothing`() {
        assertEquals(emptySet(), desired(holder, emptyList()))
        assertEquals(emptySet(), desired(77L, listOf(license())))
    }

    @Test
    fun `a role shared by two products stays while either license grants it`() {
        val stillActive = license(id = 1, product = 10, status = LicenseStatus.REVOKED)
        val other = license(id = 2, product = 13)
        assertEquals(setOf(100L, customer), desired(holder, listOf(stillActive, other)))
        assertEquals(emptySet(), desired(holder, listOf(stillActive, other.copy(staffSuspended = true))))
    }

    @Test
    fun `two granting licenses give each role once`() {
        val licenses = listOf(license(id = 1, product = 10), license(id = 2, product = 11))
        assertEquals(setOf(100L, 110L, customer), desired(holder, licenses))
    }

    @Test
    fun `subusers get the subuser role of a granting license and never the product or customer role`() {
        val grants = listOf(SubuserGrant(licenseId = 1, userId = subuser))
        assertEquals(setOf(101L), desired(subuser, listOf(license()), grants))
        assertEquals(emptySet(), desired(subuser, listOf(license(suspended = true)), grants))
        assertEquals(emptySet(), desired(subuser, listOf(license()), listOf(SubuserGrant(licenseId = 5, userId = subuser))))
        assertEquals(emptySet(), desired(subuser, listOf(license(product = 11)), listOf(SubuserGrant(licenseId = 1, userId = subuser))), "no subuser role")
        assertEquals(setOf(100L, customer), desired(holder, listOf(license()), grants), "the holder keeps the product role")
    }

    @Test
    fun `an expired license keeps granting until its grace has passed, for the holder and the subusers`() {
        val expiry = now
        val licenses = listOf(license(expiresAt = expiry))
        val grants = listOf(SubuserGrant(licenseId = 1, userId = subuser))
        val grace = mapOf(10L to Duration.ofHours(2))
        val rows = listOf(
            "inside the grace" to (expiry.plus(Duration.ofHours(2)).minusSeconds(1) to true),
            "grace over exactly" to (expiry.plus(Duration.ofHours(2)) to false),
            "past the grace" to (expiry.plus(Duration.ofHours(3)) to false),
        )
        for ((name, row) in rows) {
            val (at, granted) = row
            assertEquals(if (granted) setOf(100L, customer) else emptySet(), desired(holder, licenses, at = at, grace = grace), "holder $name")
            assertEquals(if (granted) setOf(101L) else emptySet(), desired(subuser, licenses, grants, at = at, grace = grace), "subuser $name")
        }
        assertEquals(emptySet(), desired(holder, licenses, at = expiry.plusSeconds(1)), "no grace configured")
    }

    @Test
    fun `grace is the product's own and does not revive a revoked or suspended license`() {
        val at = now.plusSeconds(60)
        val grace = mapOf(10L to Duration.ofHours(1))
        assertEquals(setOf(100L, customer), desired(holder, listOf(license(expiresAt = now)), at = at, grace = grace))
        assertEquals(emptySet(), desired(holder, listOf(license(product = 11, expiresAt = now)), at = at, grace = grace), "other product")
        assertEquals(emptySet(), desired(holder, listOf(license(expiresAt = now, status = LicenseStatus.REVOKED)), at = at, grace = grace))
        assertEquals(emptySet(), desired(holder, listOf(license(expiresAt = now, suspended = true)), at = at, grace = grace))
    }

    @Test
    fun `blocks withhold roles as worked out`() {
        val grants = listOf(SubuserGrant(licenseId = 1, userId = subuser))
        val licenses = listOf(license(id = 1, product = 10), license(id = 2, product = 11))
        val rows = listOf(
            Triple("global block on the holder: holder loses all", holder, listOf(AccessBlock(holder, null))) to emptySet<Long>(),
            Triple("global block on the holder: subuser loses too", subuser, listOf(AccessBlock(holder, null))) to emptySet(),
            Triple("block on the holder for product 10: holder keeps product 11", holder, listOf(AccessBlock(holder, 10))) to setOf(110L, customer),
            Triple("block on the holder for product 10: subuser loses it", subuser, listOf(AccessBlock(holder, 10))) to emptySet(),
            Triple("block on the holder for product 11: subuser keeps product 10", subuser, listOf(AccessBlock(holder, 11))) to setOf(101L),
            Triple("block on the subuser: holder keeps everything", holder, listOf(AccessBlock(subuser, null))) to setOf(100L, 110L, customer),
            Triple("block on the subuser: subuser loses", subuser, listOf(AccessBlock(subuser, null))) to emptySet(),
            Triple("block on the subuser for another product: subuser keeps", subuser, listOf(AccessBlock(subuser, 11))) to setOf(101L),
            Triple("block on an unrelated user changes nothing", holder, listOf(AccessBlock(50, null))) to setOf(100L, 110L, customer),
        )
        for ((input, expected) in rows) {
            val (name, user, blocks) = input
            assertEquals(expected, desired(user, licenses, grants, blocks), name)
        }
    }

    @Test
    fun `managed is every product role plus the customer role and the subuser roles`() {
        val state = RoleState(products, emptyList())
        assertEquals(setOf(100L, 110L, customer), DesiredRoles.managed(state, customer))
        assertEquals(setOf(100L, 110L), DesiredRoles.managed(state, null))
        assertEquals(setOf(100L, 110L, 101L, customer), DesiredRoles.managed(RoleState(products, emptyList(), subuserRoles = subuserRoleOf), customer))
    }

    @Test
    fun `involved users are holders and subusers`() {
        val state = RoleState(products, listOf(license()), listOf(SubuserGrant(1, subuser), SubuserGrant(404, 3)))
        assertEquals(setOf(holder, subuser), state.involvedUsers)
    }
}
