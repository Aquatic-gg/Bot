package gg.aquatic.bot.api

import gg.aquatic.bot.api.read.CatalogCache
import gg.aquatic.bot.api.read.ProductJson
import gg.aquatic.bot.api.read.PublicProductRoutes
import gg.aquatic.bot.api.service.StaffPermissionRoutes
import gg.aquatic.bot.api.write.AdminProductRoutes
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.mockk.mockk
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class OpenApiContractTest {
    private val spec: JsonObject = checkNotNull(OpenApiContractTest::class.java.getResourceAsStream("/api/openapi.json")).use {
        Json.parseToJsonElement(it.readBytes().decodeToString()).jsonObject
    }
    private val methods = setOf("get", "put", "post", "patch", "delete")

    private val full = ProductView(
        "aqua",
        "Aqua",
        ProductStatus.ACTIVE,
        listOf(Listing(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/2", 0, ListingCurrency.EUR)),
        "spigot",
        "1.21",
    )

    private fun admin(guard: ApiRateGuard) = AdminProductRoutes(
        RequestSignature(ServiceKeys(emptyMap()), MutableClock()),
        ReplayGuard(MutableClock()),
        StaffDirectory { MemberRoles.NotMember },
        RolePermissions(emptyMap()),
        mockk<ProductService>(),
        RejectionAudit(RecordingAuditTrail(), MutableClock()),
        guard,
    )

    private fun permissionRoutes(guard: ApiRateGuard) = StaffPermissionRoutes(
        RequestSignature(ServiceKeys(emptyMap()), MutableClock()),
        ReplayGuard(MutableClock()),
        StaffDirectory { MemberRoles.NotMember },
        RolePermissions(emptyMap()),
        RejectionAudit(RecordingAuditTrail(), MutableClock()),
        guard,
    )

    private fun specOperations(): Set<String> =
        spec.getValue("paths").jsonObject.flatMap { (path, item) ->
            item.jsonObject.keys.filter { it in methods }.map { "${it.uppercase()} $path" }
        }.toSet()

    private fun registered(route: Route): Set<String> {
        val own = (route.selector as? HttpMethodRouteSelector)?.let { setOf("${it.method.value} ${route.parent}") }.orEmpty()
        return own + route.children.flatMap(::registered)
    }

    private fun schemaProperties(name: String): JsonObject =
        spec.getValue("components").jsonObject.getValue("schemas").jsonObject.getValue(name).jsonObject

    private fun propertyNames(name: String): Set<String> = schemaProperties(name).getValue("properties").jsonObject.keys

    private fun requiredNames(name: String): Set<String> =
        (schemaProperties(name).getValue("required") as JsonArray).map { it.jsonPrimitive.content }.toSet()

    @Test
    fun `the endpoint table and the document list the same operations`() {
        val table = ApiEndpoint.entries.map { "${it.method} ${it.path}" }.toSet()

        assertEquals(table, specOperations())
    }

    @Test
    fun `the routes the application installs are exactly the endpoint table`() = testApplication {
        val guard = ApiRateGuard(MutableClock(), trustProxy = false, perClient = 10, total = 10)
        val cache = CatalogCache(MutableClock()) { emptyList() }
        var installed = emptySet<String>()
        application {
            val root = routing {
                with(PublicProductRoutes(cache, guard)) { install() }
                with(OpenApiRoutes(guard)) { install() }
                with(admin(guard)) { install() }
                with(permissionRoutes(guard)) { install() }
            }
            installed = registered(root)
        }
        startApplication()

        assertEquals(ApiEndpoint.entries.map { "${it.method} ${it.path}" }.toSet(), installed)
    }

    @Test
    fun `the product schema has exactly the properties the wire format has, all of them required`() {
        val wire = ProductJson.product(full)
        val versions = wire.getValue("versions").jsonObject
        val listing = wire.getValue("listings").jsonArray.single().jsonObject
        val price = listing.getValue("price").jsonObject

        assertEquals(wire.keys, propertyNames("Product"))
        assertEquals(wire.keys, requiredNames("Product"))
        assertEquals(versions.keys, propertyNames("Versions"))
        assertEquals(versions.keys, requiredNames("Versions"))
        assertEquals(listing.keys, propertyNames("Listing"))
        assertEquals(listing.keys, requiredNames("Listing"))
        assertEquals(price.keys, propertyNames("Price"))
        assertEquals(price.keys, requiredNames("Price"))
        assertEquals(ProductJson.catalog(listOf(full)).keys, propertyNames("ProductList"))
    }

    @Test
    fun `the permissions schema lists every permission key and the answer shape`() {
        val schema = schemaProperties("StaffPermissions")
        val items = schema.getValue("properties").jsonObject.getValue("permissions").jsonObject.getValue("items").jsonObject

        assertEquals(Permission.entries.map { it.key }, items.getValue("enum").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(setOf("userId", "permissions"), propertyNames("StaffPermissions"))
        assertEquals(setOf("userId", "permissions"), requiredNames("StaffPermissions"))
    }
}
