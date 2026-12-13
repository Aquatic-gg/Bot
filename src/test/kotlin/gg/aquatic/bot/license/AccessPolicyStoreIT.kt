package gg.aquatic.bot.license

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductPatch
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.RetiredRoleTable
import gg.aquatic.bot.product.Validation
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class AccessPolicyStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val log = AuditLog(database)
    private val changedRoles = mutableListOf<Pair<Long, Long?>>()
    private val store = AccessPolicyStore { productId, oldRole -> changedRoles += productId to oldRole }
    private val products = ProductService(audited)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun product(slug: String, role: Long? = null): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", role, 7L, "https://example.com/v", "1.21")).value
        assertIs<ProductResult.Ok<Product>>(products.create(staff, reason, input)).value.id
    }

    private fun set(productId: Long, policy: AccessPolicy): AccessPolicyChange =
        runBlocking { audited.write(staff, reason) { store.set(it, productId, policy) } }

    private fun read(productId: Long): AccessPolicy = runBlocking { database.transaction { store.of(this, productId) } }

    private fun retired(): Set<Long> = runBlocking { database.transaction { RetiredRoleTable.selectAll().map { it[RetiredRoleTable.roleId] }.toSet() } }

    private fun history(productId: Long) = runBlocking { log.history(AuditTarget(AuditTargetKind.PRODUCT, productId)) }

    @Test
    fun `a product without a stored policy has the defaults`() {
        val id = product("crates")

        assertEquals(AccessPolicy(), read(id))
        assertEquals(emptyMap(), runBlocking { database.transaction { store.all(this) } })
    }

    @Test
    fun `a policy is stored and audited with only the fields that changed`() {
        val id = product("crates")
        val policy = AccessPolicy(graceHours = 48, subuserRoleId = 900L, subuserLimit = 2)

        assertEquals(AccessPolicyChange.Changed(policy), set(id, policy))

        assertEquals(policy, read(id))
        assertEquals(mapOf(id to policy), runBlocking { database.transaction { store.all(this) } })
        val entry = history(id).last()
        assertEquals("product.set_access_policy", entry.action.value)
        assertEquals(mapOf<String, String?>("grace_hours" to "0", "subuser_role" to null, "subuser_limit" to "0"), entry.before?.values)
        assertEquals(mapOf<String, String?>("grace_hours" to "48", "subuser_role" to "900", "subuser_limit" to "2"), entry.after?.values)
    }

    @Test
    fun `setting the stored policy again records nothing`() {
        val id = product("crates")
        val policy = AccessPolicy(graceHours = 1)
        set(id, policy)
        val entries = history(id).size

        assertEquals(AccessPolicyChange.Unchanged(policy), set(id, policy))
        assertEquals(AccessPolicyChange.Unchanged(AccessPolicy()), set(product("tags"), AccessPolicy()))

        assertEquals(entries, history(id).size)
    }

    @Test
    fun `a missing product is reported and nothing is written`() {
        assertEquals(AccessPolicyChange.MissingProduct, set(9999L, AccessPolicy(graceHours = 1)))
    }

    @Test
    fun `changing the subuser role retires the old one in the same write and tells the listener once`() {
        val id = product("crates")
        set(id, AccessPolicy(subuserRoleId = 900L))
        changedRoles.clear()

        set(id, AccessPolicy(subuserRoleId = 901L))

        assertEquals(setOf(900L), retired())
        assertEquals(listOf<Pair<Long, Long?>>(id to 900L), changedRoles)
    }

    @Test
    fun `taking a retired role back forgets its retirement and a change of other fields does not notify`() {
        val id = product("crates")
        set(id, AccessPolicy(subuserRoleId = 900L))
        set(id, AccessPolicy(subuserRoleId = 901L))
        changedRoles.clear()

        set(id, AccessPolicy(subuserRoleId = 900L))
        assertEquals(setOf(901L), retired())
        changedRoles.clear()
        set(id, AccessPolicy(subuserRoleId = 900L, graceHours = 5))

        assertTrue(changedRoles.isEmpty(), changedRoles.toString())
    }

    @Test
    fun `a role of a product or of another product's subusers is refused`() {
        product("crates", role = 800L)
        val other = product("tags")
        val third = product("pets")
        set(other, AccessPolicy(subuserRoleId = 900L))

        assertEquals(AccessPolicyChange.RoleTaken(800L), set(third, AccessPolicy(subuserRoleId = 800L)))
        assertEquals(AccessPolicyChange.RoleTaken(900L), set(third, AccessPolicy(subuserRoleId = 900L)))
        assertEquals(AccessPolicy(), read(third))
    }

    @Test
    fun `the database refuses a role used both ways even without the store`() {
        val subuserSide = product("crates")
        set(subuserSide, AccessPolicy(subuserRoleId = 900L))

        val failure = assertFailsWith<Exception> { product("tags", role = 900L) }
        assertTrue("role_in_use" in generateSequence<Throwable>(failure) { it.cause }.mapNotNull { it.message }.joinToString(), failure.toString())

        val roleSide = product("pets", role = 800L)
        val direct = assertFailsWith<Exception> {
            runBlocking {
                database.transaction {
                    exec("INSERT INTO product_access_policy (product_id, subuser_role_id) VALUES ($roleSide, 800)")
                }
            }
        }
        assertTrue(generateSequence<Throwable>(direct) { it.cause }.any { it is SQLException && "role_in_use" in it.message.orEmpty() }, direct.toString())
    }

    @Test
    fun `a product role change to the subuser role of another product is refused by the trigger`() {
        val subuserSide = product("crates")
        set(subuserSide, AccessPolicy(subuserRoleId = 900L))
        product("tags")
        val patch = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(900L))).value

        val failure = assertFailsWith<Exception> { runBlocking { products.update(staff, reason, "tags", patch) } }

        assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { "role_in_use" in it.message.orEmpty() }, failure.toString())
    }
}
