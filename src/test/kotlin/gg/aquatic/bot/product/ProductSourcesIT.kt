package gg.aquatic.bot.product

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The V13 columns and the guards that keep a ping role apart from every role the reconciler manages. */
@Tag("integration")
class ProductSourcesIT {
    private val database = PostgresTestDatabase.startedService()
    private val products = ProductService(AuditedTransactions(database))
    private val catalog = ProductCatalog(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun product(slug: String, role: Long? = null): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", role, 7L, null, null)).value
        assertIs<ProductResult.Ok<Product>>(products.create(staff, reason, input)).value.id
    }

    private fun sql(statement: String) = runBlocking { database.transaction { exec(statement) } }

    private fun assertRefused(what: String, statement: String) {
        val failure = assertFailsWith<Exception>(what) { sql(statement) }
        val messages = generateSequence<Throwable>(failure) { it.cause }.filterIsInstance<SQLException>().map { it.message.orEmpty() }.toList()
        assertTrue(messages.any { "role_in_use" in it || "violates" in it }, "$what: $failure")
    }

    @Test
    fun `the new fields are read back and a product without them has none`() {
        val id = product("crates")
        val plain = product("pets")
        sql("UPDATE products SET bstats_plugin_id = 1234, github_repo = 'aquatic-gg/crates', ping_role_id = 555 WHERE id = $id")

        val read = checkNotNull(runBlocking { catalog.admin("crates") })
        val untouched = checkNotNull(runBlocking { catalog.admin("pets") })

        assertEquals(Triple(1234, "aquatic-gg/crates", 555L), Triple(read.bstatsPluginId, read.githubRepo, read.pingRoleId))
        assertEquals(plain, untouched.id)
        assertNull(untouched.bstatsPluginId)
        assertNull(untouched.githubRepo)
        assertNull(untouched.pingRoleId)
    }

    @Test
    fun `a ping role is refused when it is a product role, a subuser role or a retired role`() {
        val first = product("crates", role = 800L)
        val second = product("pets")
        sql("INSERT INTO product_access_policy (product_id, subuser_role_id) VALUES ($first, 900)")
        sql("INSERT INTO retired_product_roles (role_id) VALUES (950)")

        assertRefused("product role", "UPDATE products SET ping_role_id = 800 WHERE id = $second")
        assertRefused("subuser role", "UPDATE products SET ping_role_id = 900 WHERE id = $second")
        assertRefused("retired role", "UPDATE products SET ping_role_id = 950 WHERE id = $second")
        assertRefused("own role", "UPDATE products SET ping_role_id = 800 WHERE id = $first")
        sql("UPDATE products SET ping_role_id = 960 WHERE id = $second")
    }

    @Test
    fun `a product role or a subuser role is refused when it is already a ping role, and two products never share one`() {
        val first = product("crates")
        val second = product("pets")
        val third = product("tags")
        sql("UPDATE products SET ping_role_id = 700 WHERE id = $first")

        assertRefused("product role set", "UPDATE products SET discord_role_id = 700 WHERE id = $second")
        assertRefused("product role created", "INSERT INTO products (slug, name, discord_role_id, status) VALUES ('new-one', 'New', 700, 'ACTIVE')")
        assertRefused("subuser role", "INSERT INTO product_access_policy (product_id, subuser_role_id) VALUES ($second, 700)")
        assertRefused("second ping role", "UPDATE products SET ping_role_id = 700 WHERE id = $third")
    }

    @Test
    fun `a github repository is stored lower-case and belongs to one product`() {
        val first = product("crates")
        val second = product("pets")
        sql("UPDATE products SET github_repo = 'aquatic-gg/crates' WHERE id = $first")

        assertRefused("same repository", "UPDATE products SET github_repo = 'aquatic-gg/crates' WHERE id = $second")
        assertRefused("upper case", "UPDATE products SET github_repo = 'Aquatic-gg/Pets' WHERE id = $second")
        assertRefused("not owner/name", "UPDATE products SET github_repo = 'aquatic-gg' WHERE id = $second")
        assertRefused("bstats id out of range", "UPDATE products SET bstats_plugin_id = 0 WHERE id = $second")
    }
}
