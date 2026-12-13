package gg.aquatic.bot.product

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@Tag("integration")
class ProductServiceIT {
    private val database: Database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val service = ProductService(audited)
    private val licenses = LicenseStore(database)
    private val catalog = ProductCatalog(database)
    private val log = AuditLog(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun input(slug: String = "crates", role: Long? = null) =
        assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Aquatic Crates", role, 7L, "https://example.com/v", "1.21")).value

    private fun listing(marketplace: Marketplace, url: String, price: String = "9.99") =
        assertIs<Validation.Valid<ListingInput>>(ProductRules.listing(marketplace, url, price, "USD")).value

    private fun patch(name: String? = null, newSlug: String? = null) =
        assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(newSlug = newSlug, name = name)).value

    private fun <T> ok(result: ProductResult<T>): T = assertIs<ProductResult.Ok<T>>(result).value

    private fun history(id: Long) = runBlocking { log.history(AuditTarget(AuditTargetKind.PRODUCT, id)) }

    @Test
    fun `archived product is absent from the public catalog but present for staff`() = runBlocking {
        ok(service.create(staff, reason, input("crates")))
        ok(service.create(staff, reason, input("tags", role = 9L).copy(name = "Aquatic Tags")))
        ok(service.setListing(staff, reason, "crates", listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/1")))

        ok(service.archive(staff, reason, "tags"))

        assertEquals(
            listOf(
                ProductView(
                    slug = "crates",
                    name = "Aquatic Crates",
                    status = ProductStatus.ACTIVE,
                    listings = listOf(Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/1", 999, ListingCurrency.USD)),
                    versionSource = "https://example.com/v",
                    supportedVersions = "1.21",
                ),
            ),
            catalog.publicProducts(),
        )
        assertEquals(listOf("crates", "tags"), catalog.adminList().map { it.slug })
        assertEquals(ProductStatus.ARCHIVED, catalog.admin("tags")?.status)
        assertEquals(9L, catalog.admin("tags")?.discordRoleId)
        assertNull(catalog.admin("missing"))
    }

    @Test
    fun `duplicate slug is refused with one product and one audit entry`() = runBlocking {
        val first = ok(service.create(staff, reason, input("crates")))

        val second = service.create(staff, reason, input("crates"))

        assertEquals(ProductResult.Rejected(ProductError.SlugTaken("crates")), second)
        assertEquals(1, catalog.adminList().size)
        assertEquals(listOf(AuditAction("product.create")), history(first.id).map { it.action })
        assertEquals(1, log.page(AuditTarget(AuditTargetKind.PRODUCT, first.id)).entries.size)
    }

    @Test
    fun `a role can belong to one product only`() = runBlocking {
        ok(service.create(staff, reason, input("crates", role = 9L)))

        assertEquals(ProductResult.Rejected(ProductError.RoleTaken(9L)), service.create(staff, reason, input("tags", role = 9L)))
        assertEquals(listOf("crates"), catalog.adminList().map { it.slug })
    }

    @Test
    fun `edit records before and after of the changed fields only`() = runBlocking {
        val created = ok(service.create(staff, reason, input("crates")))

        val edited = ok(service.update(staff, reason, "crates", patch(name = "Crates Pro", newSlug = "crates-pro")))

        assertEquals("Crates Pro", edited.name)
        assertEquals("crates-pro", edited.slug)
        val entry = history(created.id).last()
        assertEquals(AuditAction("product.update"), entry.action)
        assertEquals(mapOf<String, String?>("name" to "Aquatic Crates", "slug" to "crates"), entry.before?.values)
        assertEquals(mapOf<String, String?>("name" to "Crates Pro", "slug" to "crates-pro"), entry.after?.values)
    }

    @Test
    fun `a role change is announced once after its commit, a refused or unrelated edit announces nothing`() = runBlocking {
        val heard = mutableListOf<Pair<Long, Long?>>()
        val listening = ProductService(audited, ProductRoleListener { id, old -> heard += id to old })
        val crates = ok(listening.create(staff, reason, input("crates")))
        ok(listening.create(staff, reason, input("tags", role = 9L).copy(name = "Aquatic Tags")))

        ok(listening.update(staff, reason, "crates", assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(name = "Renamed")).value))
        assertEquals(emptyList(), heard)

        val taken = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(9L))).value
        assertEquals(ProductResult.Rejected(ProductError.RoleTaken(9L)), listening.update(staff, reason, "crates", taken))
        assertEquals(emptyList(), heard)

        ok(listening.update(staff, reason, "crates", assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(5L))).value))
        ok(listening.update(staff, reason, "crates", assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(null))).value))
        assertEquals(listOf(crates.id to null, crates.id to 5L), heard)
    }

    @Test
    fun `an edit that changes nothing and a write to a missing product are refused without an entry`() = runBlocking {
        val created = ok(service.create(staff, reason, input("crates")))

        assertEquals(ProductResult.Rejected(ProductError.NothingToChange), service.update(staff, reason, "crates", patch(name = "Aquatic Crates")))
        assertEquals(ProductResult.Rejected(ProductError.NotFound("nope")), service.archive(staff, reason, "nope"))
        assertEquals(1, history(created.id).size)
    }

    @Test
    fun `renaming to a taken slug is refused and keeps the product`() = runBlocking {
        ok(service.create(staff, reason, input("crates")))
        ok(service.create(staff, reason, input("tags")))

        assertEquals(ProductResult.Rejected(ProductError.SlugTaken("tags")), service.update(staff, reason, "crates", patch(newSlug = "tags")))
        assertEquals(listOf("crates", "tags"), catalog.adminList().map { it.slug })
    }

    @Test
    fun `a slug is locked once a license exists while other fields stay editable`() = runBlocking {
        val created = ok(service.create(staff, reason, input("crates")))
        audited.write(staff, reason) { licenses.create(it, created.id, 424242L, LicenseSource.MANUAL) }

        assertEquals(ProductResult.Rejected(ProductError.SlugLocked("crates")), service.update(staff, reason, "crates", patch(newSlug = "crates-pro")))
        assertEquals(ProductResult.Rejected(ProductError.SlugLocked("crates")), service.update(staff, reason, "crates", patch(newSlug = "crates-pro", name = "Pro")))
        assertEquals("crates", catalog.admin("crates")?.slug)
        assertEquals("Aquatic Crates", catalog.admin("crates")?.name)
        assertEquals(listOf("product.create"), history(created.id).map { it.action.value })

        assertEquals("Pro", ok(service.update(staff, reason, "crates", patch(name = "Pro"))).name)
    }

    @Test
    fun `a product with several listings can be edited, relisted, delisted and archived`() = runBlocking {
        val created = ok(service.create(staff, reason, input("crates")))
        ok(service.setListing(staff, reason, "crates", listing(Marketplace.POLYMART, "https://polymart.org/product/1", "5")))
        ok(service.setListing(staff, reason, "crates", listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/1")))
        ok(service.setListing(staff, reason, "crates", listing(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/1", "0")))
        ok(service.update(staff, reason, "crates", patch(name = "Crates 2")))

        val replaced = ok(service.setListing(staff, reason, "crates", listing(Marketplace.POLYMART, "https://polymart.org/product/1", "7.5")))
        assertEquals(
            listOf(Marketplace.BUILTBYBIT, Marketplace.SPIGOTMC, Marketplace.POLYMART),
            replaced.listings.map { it.marketplace },
        )
        assertEquals(750, replaced.listings.last().priceMinor)

        val delisted = ok(service.removeListing(staff, reason, "crates", Marketplace.BUILTBYBIT))
        assertEquals(listOf(Marketplace.SPIGOTMC, Marketplace.POLYMART), delisted.listings.map { it.marketplace })
        assertEquals(
            ProductResult.Rejected(ProductError.ListingMissing("crates", Marketplace.BUILTBYBIT)),
            service.removeListing(staff, reason, "crates", Marketplace.BUILTBYBIT),
        )

        val archived = ok(service.archive(staff, reason, "crates"))
        assertEquals(ProductStatus.ARCHIVED, archived.status)
        assertEquals(2, archived.listings.size)
        assertEquals(ProductResult.Rejected(ProductError.AlreadyArchived("crates")), service.archive(staff, reason, "crates"))
        assertEquals(
            listOf("product.create", "product.listing_set", "product.listing_set", "product.listing_set", "product.update",
                "product.listing_set", "product.listing_remove", "product.archive"),
            history(created.id).map { it.action.value },
        )
    }

    private fun retired(): Set<Long> = runBlocking { database.transaction { ProductQueries.retiredRoles(this) } }

    private fun setRole(slug: String, role: Long?) {
        val patch = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(role))).value
        ok(runBlocking { service.update(staff, reason, slug, patch) })
    }

    @Test
    fun `a role a product gives up is retired in the same write, a role it takes again is not`() = runBlocking {
        ok(service.create(staff, reason, input("crates", role = 9L)))

        setRole("crates", 10L)
        assertEquals(setOf(9L), retired())

        setRole("crates", null)
        assertEquals(setOf(9L, 10L), retired())

        setRole("crates", 9L)
        assertEquals(setOf(10L), retired())

        ok(service.create(staff, reason, input("tags", role = 10L).copy(name = "Tags")))
        assertEquals(emptySet(), retired())
    }

    @Test
    fun `a refused role change retires nothing`() = runBlocking {
        ok(service.create(staff, reason, input("crates", role = 9L)))
        ok(service.create(staff, reason, input("tags", role = 10L).copy(name = "Tags")))

        val patch = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(10L))).value
        assertIs<ProductResult.Rejected>(service.update(staff, reason, "crates", patch))

        assertEquals(emptySet(), retired())
    }

    private fun sources(slug: String, bstats: Int? = null, repo: String? = null, ping: Long? = null, role: Long? = null) =
        assertIs<Validation.Valid<ProductInput>>(
            ProductRules.input(slug, "Product $slug", role, null, null, null, bstats, repo, ping),
        ).value

    private fun sql(statement: String) = runBlocking { database.transaction { exec(statement) } }

    @Test
    fun `source fields are stored on create and an edit audits only the ones it changes`() = runBlocking {
        val created = ok(service.create(staff, reason, sources("crates", 1234, "https://github.com/Aquatic-gg/Crates", 600L)))

        assertEquals(Triple(1234, "aquatic-gg/crates", 600L), Triple(created.bstatsPluginId, created.githubRepo, created.pingRoleId))
        val patch = assertIs<Validation.Valid<ProductPatch>>(
            ProductRules.patch(bstatsPluginId = Change.To(99), githubRepo = Change.To(null), pingRoleId = Change.Keep),
        ).value
        val edited = ok(service.update(staff, reason, "crates", patch))

        assertEquals(Triple(99, null, 600L), Triple(edited.bstatsPluginId, edited.githubRepo, edited.pingRoleId))
        val entry = history(created.id).last()
        assertEquals(mapOf<String, String?>("bstats" to "1234", "github_repo" to "aquatic-gg/crates"), entry.before?.values)
        assertEquals(mapOf<String, String?>("bstats" to "99", "github_repo" to null), entry.after?.values)
    }

    @Test
    fun `a ping role that is a product, subuser or retired role or another ping role is refused`() = runBlocking {
        val crates = ok(service.create(staff, reason, sources("crates", role = 800L)))
        ok(service.create(staff, reason, sources("pets", ping = 810L)))
        sql("INSERT INTO product_access_policy (product_id, subuser_role_id) VALUES (${crates.id}, 900)")
        sql("INSERT INTO retired_product_roles (role_id) VALUES (950)")

        for (taken in listOf(800L, 810L, 900L, 950L)) {
            assertEquals(
                ProductResult.Rejected(ProductError.PingRoleTaken(taken)),
                service.create(staff, reason, sources("new$taken", ping = taken)),
                "create with $taken",
            )
        }
        val patch = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(pingRoleId = Change.To(800L))).value
        assertEquals(ProductResult.Rejected(ProductError.PingRoleTaken(800L)), service.update(staff, reason, "pets", patch))
        assertEquals(listOf("crates", "pets"), catalog.adminList().map { it.slug })
    }

    @Test
    fun `an edit that makes a product's own role its ping role, or the reverse, is refused as the same role`() = runBlocking {
        ok(service.create(staff, reason, sources("crates", role = 800L)))
        ok(service.create(staff, reason, sources("pets", ping = 810L)))

        val pingToOwnRole = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(pingRoleId = Change.To(800L))).value
        val roleToOwnPing = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(discordRoleId = Change.To(810L))).value

        assertEquals(ProductResult.Rejected(ProductError.SameRoles), service.update(staff, reason, "crates", pingToOwnRole))
        assertEquals(ProductResult.Rejected(ProductError.SameRoles), service.update(staff, reason, "pets", roleToOwnPing))
    }

    @Test
    fun `a product role that is already a ping role is refused as a product role`() = runBlocking {
        ok(service.create(staff, reason, sources("crates", ping = 700L)))

        assertEquals(ProductResult.Rejected(ProductError.RoleTaken(700L)), service.create(staff, reason, sources("pets", role = 700L)))
    }

    @Test
    fun `a github repository differing only in case is refused for a second product`() = runBlocking {
        ok(service.create(staff, reason, sources("crates", repo = "aquatic-gg/crates")))

        assertEquals(
            ProductResult.Rejected(ProductError.GithubRepoTaken("aquatic-gg/crates")),
            service.create(staff, reason, sources("pets", repo = "Aquatic-GG/Crates")),
        )
    }
}
