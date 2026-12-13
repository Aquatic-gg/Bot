package gg.aquatic.bot.api

import gg.aquatic.bot.api.read.CatalogCache
import gg.aquatic.bot.api.read.ProductJson
import gg.aquatic.bot.api.read.PublicProductRoutes
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.staff.StaffJson
import gg.aquatic.bot.app.ServiceRoutes
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.lookup.LicenseDetail
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.TicketPriority
import gg.aquatic.bot.ticket.TicketStatus
import java.time.Instant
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

    private val ref = UserProfile.ProductRef(7, "aqua", "Aqua")

    private val profile = UserProfile(
        1,
        listOf(UserProfile.Held(2, ref, LicenseSource.MANUAL, LicenseStatus.ACTIVE, false, Instant.EPOCH, true)),
        listOf(UserProfile.Grant(2, ref, 3, SubuserStatus.ACTIVE, Instant.EPOCH)),
        listOf(UserProfile.Grant(4, ref, 5, SubuserStatus.PENDING, Instant.EPOCH)),
        listOf(UserProfile.Punished(6, PunishmentType.WARN, ref, Instant.EPOCH, null)),
        listOf(UserProfile.Opened(7, ref, TicketStatus.OPEN, TicketPriority.NORMAL, Instant.EPOCH, null, 8)),
    )

    private fun serviceRoutes() = ServiceRoutes.create(
        ServiceKeys(emptyMap()),
        StaffDirectory { MemberRoles.NotMember },
        RolePermissions(emptyMap()),
        mockk<ProductService>(),
        mockk<LicenseService>(),
        mockk<SubuserService>(),
        mockk<UserLookup>(),
        mockk<ProductCatalog>(),
        RejectionAudit(RecordingAuditTrail(), MutableClock()),
        trustProxy = false,
        clock = MutableClock(),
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
                serviceRoutes().forEach { with(it) { install() } }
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

    @Test
    fun `the staff schemas have exactly the properties the staff wire format has, all of them required`() {
        val wire = StaffJson.profile(profile)
        val held = wire.getValue("licenses").jsonArray.single().jsonObject
        val grant = wire.getValue("shared").jsonArray.single().jsonObject
        val punishment = wire.getValue("punishments").jsonArray.single().jsonObject
        val ticket = wire.getValue("tickets").jsonArray.single().jsonObject
        val detail = StaffJson.detail(LicenseDetail(1, profile.licenses.single(), profile.shared))
        val granted = StaffJson.granted(License(2, 7, 1, LicenseSource.MANUAL, LicenseStatus.ACTIVE, null, false), ref)
            .getValue("license").jsonObject

        val shapes = mapOf(
            "UserProfile" to wire,
            "LicenseHeld" to held,
            "LicenseGrant" to grant,
            "LicensePunishment" to punishment,
            "LicenseTicket" to ticket,
            "LicenseProduct" to held.getValue("product").jsonObject,
            "LicenseDetail" to detail,
            "AdminLicense" to granted,
            "LicenseRevoked" to StaffJson.revoked(1, 1),
            "LicenseExtended" to StaffJson.extended(1, Instant.EPOCH),
            "SubuserRemoved" to StaffJson.removed(true),
        )
        for ((schema, json) in shapes) {
            assertEquals(json.keys, propertyNames(schema), schema)
            assertEquals(json.keys, requiredNames(schema), schema)
        }
    }

    @Test
    fun `the error codes of the staff routes are all documented`() {
        val documented = spec.toString()

        for (error in listOf(ApiError.SELF_ACTION, ApiError.ALREADY_GRANTING, ApiError.NOTHING_TO_REVOKE, ApiError.NO_LICENSE, ApiError.NO_EXPIRY, ApiError.NOT_SUBUSER)) {
            assertEquals(true, error.code in documented, error.code)
        }
    }
}
