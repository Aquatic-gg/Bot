package gg.aquatic.bot.panel.screen

import gg.aquatic.bot.api.read.CatalogCache
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.panel.PanelTestKit
import gg.aquatic.bot.panel.PanelTestKit.Companion.STAFF_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.STAFF_USER
import gg.aquatic.bot.panel.PanelTestKit.Companion.sessionCookie
import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class ProductsScreenIT {
    private val database = PostgresTestDatabase.startedService()
    private val catalog = ProductCatalog(database)
    private val cache = CatalogCache(MutableClock()) { catalog.publicProducts() }
    private val committed = AtomicInteger()
    private val service = ProductService(AuditedTransactions(database), changeListener = {
        committed.incrementAndGet()
        cache.invalidate()
    })
    private val log = AuditLog(database)
    private val kit = PanelTestKit(
        config = PanelTestKit.configFor("https://panel.example").copy(
            rolePermissions = mapOf(
                STAFF_ROLE to setOf(Permission.DASHBOARD_VIEW),
                MANAGER_ROLE to setOf(Permission.DASHBOARD_VIEW, Permission.PRODUCTS_MANAGE),
            ),
        ),
        screens = { _, _ -> listOf(ProductsScreen(service, catalog)) },
    )
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun input(slug: String, name: String = "Aquatic Crates") =
        assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, name, null, null, "https://example.com/v", "1.21")).value

    private fun history(slug: String): List<AuditEntry> = runBlocking {
        val id = checkNotNull(catalog.admin(slug)).id
        log.history(AuditTarget(AuditTargetKind.PRODUCT, id))
    }

    private fun createForm(slug: String, name: String = "Aquatic Crates") = mapOf(
        "slug" to slug,
        "name" to name,
        "version_source" to "https://example.com/v",
        "supported_versions" to "1.21",
        "reason" to "because tests",
    )

    private suspend fun HttpClient.send(path: String, form: Map<String, String>, csrf: Boolean = true): HttpResponse {
        val session = kit.loggedIn(roleIds = setOf(MANAGER_ROLE))
        return kit.post(this, path, session, csrf = if (csrf) session.session.csrfToken else null, form = form)
    }

    @Test
    fun `staff without products manage cannot see or write products`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn(roleIds = setOf(STAFF_ROLE))

        val page = kit.get(client, "/panel/products", sessionCookie(session.cookie))
        val write = kit.post(client, "/panel/products", session, form = createForm("crates"))

        assertEquals(HttpStatusCode.Forbidden, page.status)
        assertEquals(HttpStatusCode.Forbidden, write.status)
        assertTrue(catalog.adminList().isEmpty())
        assertEquals(2, kit.audit.of(PanelAuditAction.PERMISSION_DENIED).size)
    }

    @Test
    fun `a panel create writes the same audit entry as the service the slash command uses`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn(roleIds = setOf(MANAGER_ROLE))

        val response = kit.post(client, "/panel/products", session, form = createForm("panel-made"))
        service.create(Actor.Staff(STAFF_USER), reason, input("direct-made"))

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("/panel/products/panel-made", response.headers["HX-Redirect"])
        val panel = history("panel-made").single()
        val direct = history("direct-made").single()
        assertEquals(direct.action, panel.action)
        assertEquals(Actor.Staff(STAFF_USER), panel.actor)
        assertEquals(direct.actor, panel.actor)
        assertEquals(direct.reason, panel.reason)
        assertEquals(checkNotNull(direct.after).values.keys, checkNotNull(panel.after).values.keys)
        assertEquals(1, kit.audit.of(PanelAuditAction.ACTION).size)
    }

    @Test
    fun `an invalid create answers 422 with errors on each field and writes nothing`() = testApplication {
        val client = kit.start(this)

        val response = client.send("/panel/products", mapOf("slug" to "Bad Slug", "name" to "", "reason" to "x"))

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, "The slug must be 2 to 32 characters")
        assertContains(body, "The name must be 1 to 100 characters.")
        assertContains(body, "The reason must be 3 to")
        assertContains(body, "aria-describedby=\"create-form-slug-error\"")
        assertContains(body, "aria-describedby=\"create-form-name-error\"")
        assertContains(body, "aria-invalid=\"true\"")
        assertContains(body, "value=\"Bad Slug\"")
        assertTrue(catalog.adminList().isEmpty())
        assertEquals(0, committed.get())
    }

    @Test
    fun `edit listing archive and refusals go through the service`() = testApplication {
        val client = kit.start(this)
        service.create(Actor.Staff(STAFF_USER), reason, input("crates"))
        service.create(Actor.Staff(STAFF_USER), reason, input("tags", "Aquatic Tags"))
        val base = committed.get()

        val edit = client.send("/panel/products/crates/edit", mapOf("name" to "Crates Four", "reason" to "rename"))
        assertEquals(HttpStatusCode.OK, edit.status)
        assertEquals("Crates Four", catalog.admin("crates")?.name)

        val nothing = client.send("/panel/products/crates/edit", mapOf("reason" to "no change"))
        assertEquals(HttpStatusCode.UnprocessableEntity, nothing.status)
        assertContains(nothing.bodyAsText(), "Nothing would change.")

        val taken = client.send("/panel/products/crates/edit", mapOf("new_slug" to "tags", "reason" to "clash"))
        assertEquals(HttpStatusCode.UnprocessableEntity, taken.status)
        assertContains(taken.bodyAsText(), "aria-describedby=\"edit-form-new_slug-error\"")

        val cleared = client.send("/panel/products/crates/edit", mapOf("clear_version_source" to "1", "reason" to "drop it"))
        assertEquals(HttpStatusCode.OK, cleared.status)
        assertNull(catalog.admin("crates")?.versionSource)

        val set = client.send(
            "/panel/products/crates/listings",
            mapOf("marketplace" to "BUILTBYBIT", "url" to "https://builtbybit.com/resources/1", "price" to "9.99", "currency" to "USD", "reason" to "list it"),
        )
        assertEquals(HttpStatusCode.OK, set.status)
        assertEquals(Marketplace.BUILTBYBIT, catalog.admin("crates")?.listings?.single()?.marketplace)

        val unknown = client.send(
            "/panel/products/crates/listings",
            mapOf("marketplace" to "NOWHERE", "url" to "https://builtbybit.com/resources/1", "price" to "9.99", "currency" to "USD", "reason" to "list it"),
        )
        assertEquals(HttpStatusCode.UnprocessableEntity, unknown.status)
        assertContains(unknown.bodyAsText(), "Choose a marketplace.")

        val badMarketplacePath = client.send("/panel/products/crates/listings/NOWHERE/remove", mapOf("reason" to "gone"))
        assertEquals(HttpStatusCode.NotFound, badMarketplacePath.status)

        val removed = client.send("/panel/products/crates/listings/BUILTBYBIT/remove", mapOf("reason" to "gone"))
        assertEquals(HttpStatusCode.OK, removed.status)
        val removedAgain = client.send("/panel/products/crates/listings/BUILTBYBIT/remove", mapOf("reason" to "gone"))
        assertEquals(HttpStatusCode.UnprocessableEntity, removedAgain.status)

        val archived = client.send("/panel/products/crates/archive", mapOf("reason" to "retired"))
        assertEquals(HttpStatusCode.OK, archived.status)
        assertEquals(ProductStatus.ARCHIVED, catalog.admin("crates")?.status)
        val archivedAgain = client.send("/panel/products/crates/archive", mapOf("reason" to "retired"))
        assertEquals(HttpStatusCode.UnprocessableEntity, archivedAgain.status)
        assertContains(archivedAgain.bodyAsText(), "already archived")

        assertEquals(
            setOf("product.create", "product.update", "product.listing_set", "product.listing_remove", "product.archive"),
            history("crates").map { it.action.value }.toSet(),
        )
        assertEquals(base + 5, committed.get())
    }

    @Test
    fun `a missing CSRF token writes nothing and a bad slug or product page is a 404`() = testApplication {
        val client = kit.start(this)

        val rejected = client.send("/panel/products", createForm("crates"), csrf = false)
        val badSlug = client.send("/panel/products/Bad_Slug/edit", mapOf("name" to "x", "reason" to "because"))
        val page = kit.get(client, "/panel/products/ghost", sessionCookie(kit.loggedIn(roleIds = setOf(MANAGER_ROLE)).cookie))

        assertEquals(HttpStatusCode.Forbidden, rejected.status)
        assertEquals(HttpStatusCode.NotFound, badSlug.status)
        assertEquals(HttpStatusCode.NotFound, page.status)
        assertTrue(catalog.adminList().isEmpty())
        assertEquals(0, committed.get())
    }

    @Test
    fun `a write to a product that is gone answers the form fragment htmx swaps`() = testApplication {
        val client = kit.start(this)

        val missing = client.send("/panel/products/ghost/archive", mapOf("reason" to "because"))

        assertEquals(HttpStatusCode.UnprocessableEntity, missing.status)
        assertContains(missing.bodyAsText(), "No such product.")
        assertEquals(0, committed.get())
    }

    @Test
    fun `a body that cannot be read answers the form fragment with a form error`() = testApplication {
        val client = kit.start(this)

        val tooLarge = client.send("/panel/products", createForm("crates") + ("reason" to "x".repeat(9000)))

        assertEquals(HttpStatusCode.UnprocessableEntity, tooLarge.status)
        assertContains(tooLarge.bodyAsText(), "The form is too large.")
        assertContains(tooLarge.bodyAsText(), "role=\"alert\"")
        assertTrue(catalog.adminList().isEmpty())
    }

    @Test
    fun `a panel change reaches the public API`() = testApplication {
        val client = kit.start(this)

        client.send("/panel/products", createForm("crates"))
        assertEquals(1, committed.get())
        assertNotNull(cache.get().bySlug["crates"])

        client.send("/panel/products", createForm("Bad Slug"))
        assertEquals(1, committed.get())

        client.send("/panel/products/crates/archive", mapOf("reason" to "retired"))
        assertEquals(2, committed.get())
        assertNull(cache.get().bySlug["crates"])
    }

    @Test
    fun `product text is escaped`() = testApplication {
        val client = kit.start(this)
        val result = service.create(Actor.Staff(STAFF_USER), reason, input("crates", "<b>x</b>"))
        assertIs<ProductResult.Ok<*>>(result)
        val cookie = sessionCookie(kit.loggedIn(roleIds = setOf(MANAGER_ROLE)).cookie)

        val list = kit.get(client, "/panel/products", cookie).bodyAsText()
        val detail = kit.get(client, "/panel/products/crates", cookie).bodyAsText()

        for (body in listOf(list, detail)) {
            assertContains(body, "&lt;b&gt;x&lt;/b&gt;")
            assertFalse(body.contains("<b>x</b>"))
        }
    }

    private companion object {
        const val MANAGER_ROLE = 30L
    }
}
