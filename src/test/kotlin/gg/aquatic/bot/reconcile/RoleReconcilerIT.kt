package gg.aquatic.bot.reconcile

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.AccessPolicy
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductPatch
import gg.aquatic.bot.product.ProductQueries
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRoleListener
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Tag
import java.time.Clock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@Tag("integration")
class RoleReconcilerIT {
    private val database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val store = LicenseStore(database)
    private var service = ProductService(audited)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private val crates = product("crates", CRATES_ROLE)
    private val tags = product("tags", TAGS_ROLE)

    private fun product(slug: String, roleId: Long): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, slug, roleId, null, null, null)).value
        assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
    }

    private fun license(productId: Long, holder: Long, status: LicenseStatus = LicenseStatus.ACTIVE): License = runBlocking {
        audited.write(staff, reason) { scope ->
            store.create(scope, productId, holder, LicenseSource.MANUAL).also { if (status != LicenseStatus.ACTIVE) store.setStatus(scope, it.id, status) }
        }
    }

    private fun reconciler(
        gateway: GuildRoleGateway,
        grants: SubuserGrants = SubuserGrants.None,
        clock: Clock = Clock.systemUTC(),
        blocks: AccessBlocks = AccessBlocks.None,
    ): RoleReconciler =
        RoleReconciler(database, store, gateway, CUSTOMER_ROLE, grants, blocks, limiter = RoleChangeLimiter(changes = 1_000), now = clock::instant)
            .also { runBlocking { it.start() } }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(10) }

    @Test
    fun `a missing product role and the customer role are added`() = runBlocking {
        license(crates, 1L)
        val gateway = FakeGuildRoleGateway(mapOf(1L to setOf(UNMANAGED)))

        reconciler(gateway).reconcile(1L)

        assertEquals(setOf(UNMANAGED, CRATES_ROLE, CUSTOMER_ROLE), gateway.members.getValue(1L))
    }

    @Test
    fun `a managed role without a license is removed and an unmanaged one is never touched`() = runBlocking {
        license(crates, 2L, LicenseStatus.REVOKED)
        val gateway = FakeGuildRoleGateway(mapOf(2L to setOf(CRATES_ROLE, TAGS_ROLE, CUSTOMER_ROLE, UNMANAGED)))

        reconciler(gateway).reconcile(2L)

        assertEquals(setOf(UNMANAGED), gateway.members.getValue(2L))
        assertEquals(listOf(CRATES_ROLE, TAGS_ROLE, CUSTOMER_ROLE).map { "remove 2 $it" }.toSet(), gateway.changes().toSet())
    }

    @Test
    fun `a second pass over a settled member makes no change, a manual removal is restored`() = runBlocking {
        license(crates, 1L)
        val gateway = FakeGuildRoleGateway(mapOf(1L to emptySet()))
        val reconciler = reconciler(gateway)
        reconciler.reconcile(1L)
        gateway.calls.clear()

        reconciler.reconcile(1L)
        assertEquals(emptyList(), gateway.changes())

        gateway.members[1L] = setOf(CUSTOMER_ROLE)
        reconciler.reconcile(1L)
        assertEquals(listOf("add 1 $CRATES_ROLE"), gateway.changes())
    }

    @Test
    fun `a user who is not in the guild is skipped`() = runBlocking {
        license(crates, 3L)
        val gateway = FakeGuildRoleGateway()

        reconciler(gateway).reconcile(3L)

        assertEquals(listOf("read 3"), gateway.calls)
    }

    @Test
    fun `a refused change is skipped and the member's other changes still run, a departed member stops them`() = runBlocking {
        license(crates, 1L)
        license(crates, 2L)
        val gateway = FakeGuildRoleGateway(mapOf(1L to emptySet(), 2L to emptySet()))
        gateway.results["add 1 $CRATES_ROLE"] = RoleChangeResult.Denied("hierarchy")
        gateway.results["add 2 $CRATES_ROLE"] = RoleChangeResult.NotMember
        val reconciler = reconciler(gateway)

        reconciler.reconcile(1L)
        reconciler.reconcile(2L)

        assertEquals(setOf(CUSTOMER_ROLE), gateway.members.getValue(1L))
        assertEquals(setOf("add 1 $CRATES_ROLE", "add 1 $CUSTOMER_ROLE", "add 2 $CRATES_ROLE"), gateway.changes().toSet())
        assertEquals(emptySet(), gateway.members.getValue(2L))
    }

    @Test
    fun `a state that cannot be loaded removes nothing`() = runBlocking {
        license(crates, 4L, LicenseStatus.REVOKED)
        val gateway = FakeGuildRoleGateway(mapOf(4L to setOf(CRATES_ROLE, CUSTOMER_ROLE)))

        assertFailsWith<IllegalStateException> { reconciler(gateway, SubuserGrants { error("grants unavailable") }).reconcile(4L) }

        assertEquals(emptyList(), gateway.calls)
        assertEquals(setOf(CRATES_ROLE, CUSTOMER_ROLE), gateway.members.getValue(4L))
    }

    @Test
    fun `a full pass reconciles license holders and role holders, and one failing user does not stop the rest`() = runBlocking {
        license(crates, 1L)
        license(tags, 2L)
        val gateway = FakeGuildRoleGateway(mapOf(1L to emptySet(), 2L to emptySet(), 3L to setOf(TAGS_ROLE, UNMANAGED)))
        gateway.failingReads += 2L
        val reconciler = reconciler(gateway)

        reconciler.fullPass()
        eventually { gateway.members.getValue(1L).size == 2 && gateway.members.getValue(3L) == setOf(UNMANAGED) }

        assertEquals(setOf(CRATES_ROLE, CUSTOMER_ROLE), gateway.members.getValue(1L))
        assertEquals(emptySet(), gateway.members.getValue(2L))
        assertEquals(setOf(UNMANAGED), gateway.members.getValue(3L))
        reconciler.stop()
    }

    @Test
    fun `a license change enqueues the holder only after its commit`() = runBlocking {
        val gateway = FakeGuildRoleGateway(mapOf(5L to emptySet()))
        val reconciler = reconciler(gateway)
        val writer = LicenseStore(database, reconciler)

        audited.write(staff, reason) { writer.create(it, crates, 5L, LicenseSource.MANUAL) }
        eventually { gateway.members.getValue(5L) == setOf(CRATES_ROLE, CUSTOMER_ROLE) }

        gateway.calls.clear()
        assertFailsWith<IllegalStateException> {
            audited.write(staff, reason) {
                writer.create(it, tags, 5L, LicenseSource.MANUAL)
                error("later step failed")
            }
        }
        gateway.members[6L] = emptySet()
        reconciler.enqueue(6L)
        eventually { "read 6" in gateway.calls }
        assertEquals(listOf("read 6"), gateway.calls.toList())
        reconciler.stop()
    }

    private fun changeRole(slug: String, role: Long?) = runBlocking {
        val patch = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(role))).value
        assertIs<ProductResult.Ok<Product>>(service.update(staff, reason, slug, patch))
    }

    @Test
    fun `a changed product role is taken from every holder and the new one given to the license holders without a full pass`() = runBlocking {
        license(crates, 1L)
        license(crates, 2L, LicenseStatus.REVOKED)
        val gateway = FakeGuildRoleGateway(
            mapOf(1L to setOf(CRATES_ROLE, CUSTOMER_ROLE), 2L to setOf(CRATES_ROLE, UNMANAGED), 3L to setOf(CRATES_ROLE), 4L to setOf(TAGS_ROLE)),
        )
        val reconciler = reconciler(gateway)
        service = ProductService(audited, reconciler)

        changeRole("crates", NEW_ROLE)
        eventually {
            gateway.members.getValue(1L) == setOf(NEW_ROLE, CUSTOMER_ROLE) && gateway.members.getValue(2L) == setOf(UNMANAGED) &&
                gateway.members.getValue(3L).isEmpty()
        }

        assertEquals(setOf(TAGS_ROLE), gateway.members.getValue(4L))
        reconciler.stop()
    }

    @Test
    fun `a cleared product role is taken from every holder, the customer role stays with the license`() = runBlocking {
        license(crates, 1L)
        val gateway = FakeGuildRoleGateway(mapOf(1L to setOf(CRATES_ROLE, CUSTOMER_ROLE), 3L to setOf(CRATES_ROLE)))
        val reconciler = reconciler(gateway)
        service = ProductService(audited, reconciler)

        changeRole("crates", null)
        eventually { gateway.members.getValue(1L) == setOf(CUSTOMER_ROLE) && gateway.members.getValue(3L).isEmpty() }

        reconciler.stop()
    }

    private fun retired(): Set<Long> = runBlocking { database.transaction { ProductQueries.retiredRoles(this) } }

    @Test
    fun `a role move whose member search fails leaves the role retired and the next full pass finishes it`() = runBlocking {
        license(crates, 1L)
        val inner = FakeGuildRoleGateway(mapOf(1L to setOf(CRATES_ROLE, CUSTOMER_ROLE), 3L to setOf(CRATES_ROLE)))
        val gateway = ScriptedGuildRoleGateway(inner).also { it.failingSearches = 1 }
        val reconciler = reconciler(gateway)
        service = ProductService(audited, reconciler)

        changeRole("crates", NEW_ROLE)
        eventually { gateway.failingSearches == 0 }

        assertEquals(setOf(CRATES_ROLE), retired())
        assertEquals(setOf(CRATES_ROLE), inner.members.getValue(3L))

        reconciler.fullPass()

        assertEquals(emptySet(), inner.members.getValue(3L))
        assertEquals(emptySet(), retired())
        reconciler.stop()
    }

    @Test
    fun `a role move that never ran is finished by a full pass`() = runBlocking {
        val gateway = FakeGuildRoleGateway(mapOf(3L to setOf(CRATES_ROLE, UNMANAGED)))
        val reconciler = reconciler(gateway)

        changeRole("crates", null)
        assertEquals(setOf(CRATES_ROLE), retired())
        reconciler.fullPass()

        assertEquals(setOf(UNMANAGED), gateway.members.getValue(3L))
        assertEquals(emptySet(), retired())
        reconciler.stop()
    }

    @Test
    fun `a retired role whose removal fails for one holder stays retired until a later pass takes it`() = runBlocking {
        val gateway = FakeGuildRoleGateway(mapOf(3L to setOf(CRATES_ROLE), 4L to setOf(CRATES_ROLE)))
        gateway.results["remove 3 $CRATES_ROLE"] = RoleChangeResult.Failed("server error")
        val reconciler = reconciler(gateway)
        changeRole("crates", null)

        reconciler.fullPass()
        assertEquals(setOf(CRATES_ROLE), retired())
        assertEquals(emptySet(), gateway.members.getValue(4L))

        reconciler.reconcile(3L)
        assertEquals(setOf(CRATES_ROLE), retired())
        assertEquals(setOf(CRATES_ROLE), gateway.members.getValue(3L))

        gateway.results.clear()
        reconciler.fullPass()
        assertEquals(emptySet(), gateway.members.getValue(3L))
        assertEquals(emptySet(), retired())
        reconciler.stop()
    }

    @Test
    fun `a retired role the bot may not manage is tried once per pass, not once per holder, and stays retired`() = runBlocking {
        val gateway = FakeGuildRoleGateway(mapOf(3L to setOf(CRATES_ROLE), 4L to setOf(CRATES_ROLE)))
        gateway.results["remove 3 $CRATES_ROLE"] = RoleChangeResult.Denied("hierarchy")
        gateway.results["remove 4 $CRATES_ROLE"] = RoleChangeResult.Denied("hierarchy")
        val reconciler = reconciler(gateway)
        changeRole("crates", null)

        fun removals() = gateway.changes().count { it.startsWith("remove") && it.endsWith(" $CRATES_ROLE") }

        // One release attempt, then the queue reconciles each of the two holders once.
        reconciler.fullPass()
        eventually { removals() >= 3 }
        delay(200)
        assertEquals(3, removals())
        assertEquals(setOf(CRATES_ROLE), retired())

        reconciler.fullPass()
        eventually { removals() >= 6 }
        delay(200)
        assertEquals(6, removals())
        assertEquals(setOf(CRATES_ROLE), retired())
        reconciler.stop()
    }

    @Test
    fun `a role given up and taken back while its move runs is not taken from the members the move has not reached`() = runBlocking {
        val inner = FakeGuildRoleGateway(mapOf(3L to setOf(CRATES_ROLE), 4L to setOf(CRATES_ROLE)))
        val gateway = ScriptedGuildRoleGateway(inner).also { it.removalGate = CompletableDeferred() }
        val reconciler = reconciler(gateway)
        service = ProductService(audited, reconciler)

        changeRole("crates", NEW_ROLE)
        withTimeout(10_000) { gateway.removalHeld.await() }
        changeRole("crates", CRATES_ROLE)
        gateway.removalGate?.complete(Unit)
        eventually { retired().isEmpty() }

        assertEquals(1, inner.changes().count { it.startsWith("remove") && it.endsWith(" $CRATES_ROLE") })
        assertEquals(1, inner.members.values.count { CRATES_ROLE in it })
        reconciler.stop()
    }

    @Test
    fun `a role move does not forget a later retirement of the same role made while it ran`() = runBlocking {
        val inner = FakeGuildRoleGateway(mapOf(3L to setOf(CRATES_ROLE), 4L to setOf(CRATES_ROLE)))
        val gateway = ScriptedGuildRoleGateway(inner).also { it.removalGate = CompletableDeferred() }
        val reconciler = reconciler(gateway)
        service = ProductService(audited, reconciler)

        changeRole("crates", NEW_ROLE)
        withTimeout(10_000) { gateway.removalHeld.await() }
        changeRole("crates", CRATES_ROLE)
        changeRole("crates", NEW_ROLE)
        gateway.failingSearches = 1
        gateway.removalGate?.complete(Unit)
        eventually { gateway.failingSearches == 0 }

        assertEquals(setOf(CRATES_ROLE), retired())
        reconciler.stop()
    }

    @Test
    fun `stop waits for a role move in flight`() = runBlocking {
        val inner = FakeGuildRoleGateway(mapOf(3L to setOf(CRATES_ROLE)))
        val gateway = ScriptedGuildRoleGateway(inner).also { it.removalGate = CompletableDeferred() }
        val reconciler = reconciler(gateway)
        service = ProductService(audited, reconciler)

        changeRole("crates", NEW_ROLE)
        withTimeout(10_000) { gateway.removalHeld.await() }
        reconciler.stop()

        assertEquals(true, gateway.removalInterrupted)
        assertEquals(setOf(CRATES_ROLE), retired())
    }

    @Test
    fun `reconciling a member reads only their own and shared licenses and still grants a shared one`() = runBlocking {
        val shared = license(crates, 1L)
        policy(crates, AccessPolicy(subuserRoleId = SUBUSER_ROLE, subuserLimit = 1))
        repeat(20) { license(tags, 100L + it) }
        val gateway = FakeGuildRoleGateway(mapOf(9L to emptySet(), 100L to emptySet()))
        val reconciler = reconciler(gateway, SubuserGrants { listOf(SubuserGrant(shared.id, 9L)) })

        reconciler.reconcile(9L)
        reconciler.reconcile(100L)

        assertEquals(setOf(SUBUSER_ROLE), gateway.members.getValue(9L))
        assertEquals(setOf(TAGS_ROLE, CUSTOMER_ROLE), gateway.members.getValue(100L))
    }

    @Test
    fun `reconciling one member asks the seams for that member only and the holder's block still reaches a subuser`() = runBlocking {
        val shared = license(crates, 1L)
        policy(crates, AccessPolicy(subuserRoleId = SUBUSER_ROLE, subuserLimit = 2))
        val grants = object : SubuserGrants {
            override fun all(): List<SubuserGrant> = error("a single member's reconcile must not read every grant")
            override fun of(userId: Long): List<SubuserGrant> =
                listOf(SubuserGrant(shared.id, 9L), SubuserGrant(shared.id, 10L)).filter { it.userId == userId }
        }
        val asked = mutableListOf<Collection<Long>>()
        val blocks = object : AccessBlocks {
            override fun all(): List<AccessBlock> = error("a single member's reconcile must not read every block")
            override fun of(userIds: Collection<Long>): List<AccessBlock> {
                asked += userIds
                return listOf(AccessBlock(1L, null), AccessBlock(500L, null)).filter { it.userId in userIds }
            }
        }
        val gateway = FakeGuildRoleGateway(mapOf(9L to emptySet()))

        reconciler(gateway, grants, blocks = blocks).reconcile(9L)

        assertEquals(setOf(1L, 9L), asked.single().toSet())
        assertEquals(emptySet(), gateway.members.getValue(9L))
    }

    @Test
    fun `an expired license keeps its roles through the product's grace and loses them after it, holder and subuser alike`() = runBlocking {
        val clock = MutableClock()
        val expiry = clock.instant().plus(Duration.ofDays(1))
        val granted = license(crates, 1L)
        write { store.setExpiry(it, granted.id, expiry) }
        policy(crates, AccessPolicy(graceHours = 2, subuserRoleId = SUBUSER_ROLE, subuserLimit = 1))
        val gateway = FakeGuildRoleGateway(mapOf(1L to emptySet(), 9L to emptySet()))
        val reconciler = reconciler(gateway, SubuserGrants { listOf(SubuserGrant(granted.id, 9L)) }, clock)

        clock.advance(Duration.ofDays(1).plusHours(2).minusSeconds(1))
        reconciler.reconcile(1L)
        reconciler.reconcile(9L)
        assertEquals(setOf(CRATES_ROLE, CUSTOMER_ROLE), gateway.members.getValue(1L))
        assertEquals(setOf(SUBUSER_ROLE), gateway.members.getValue(9L))

        clock.advance(Duration.ofSeconds(1))
        reconciler.reconcile(1L)
        reconciler.reconcile(9L)
        assertEquals(emptySet(), gateway.members.getValue(1L))
        assertEquals(emptySet(), gateway.members.getValue(9L))
    }

    @Test
    fun `a subuser role no product gives any more is not in use and is taken from its holders once retired`() = runBlocking {
        val shared = license(crates, 1L)
        policy(crates, AccessPolicy(subuserRoleId = SUBUSER_ROLE, subuserLimit = 1))
        val gateway = FakeGuildRoleGateway(mapOf(9L to setOf(SUBUSER_ROLE)))
        val reconciler = reconciler(gateway, SubuserGrants { listOf(SubuserGrant(shared.id, 9L)) })

        reconciler.reconcile(9L)
        assertEquals(setOf(SUBUSER_ROLE), gateway.members.getValue(9L))

        policy(crates, AccessPolicy(subuserRoleId = null, subuserLimit = 1))
        reconciler.reconcile(9L)
        assertEquals(emptySet(), gateway.members.getValue(9L))
    }

    @Test
    fun `a subuser role changed through the policy store moves the current subusers to the new role`() = runBlocking {
        val shared = license(crates, 1L)
        policy(crates, AccessPolicy(subuserRoleId = SUBUSER_ROLE, subuserLimit = 1))
        val gateway = FakeGuildRoleGateway(mapOf(9L to setOf(SUBUSER_ROLE)))
        val reconciler = reconciler(gateway, SubuserGrants { listOf(SubuserGrant(shared.id, 9L)) })

        policy(crates, AccessPolicy(subuserRoleId = NEW_ROLE, subuserLimit = 1), reconciler)

        eventually { gateway.members.getValue(9L) == setOf(NEW_ROLE) }
        reconciler.stop()
    }

    private fun <T> write(block: (gg.aquatic.bot.audit.AuditScope) -> T): T = runBlocking { audited.write(staff, reason, block) }

    private fun policy(productId: Long, policy: AccessPolicy, listener: ProductRoleListener = ProductRoleListener.None) {
        write { AccessPolicyStore(listener).set(it, productId, policy) }
    }

    private companion object {
        const val NEW_ROLE = 300L
        const val CRATES_ROLE = 100L
        const val TAGS_ROLE = 200L
        const val SUBUSER_ROLE = 150L
        const val CUSTOMER_ROLE = 900L
        const val UNMANAGED = 555L
    }
}
