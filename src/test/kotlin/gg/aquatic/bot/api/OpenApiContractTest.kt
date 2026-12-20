package gg.aquatic.bot.api

import gg.aquatic.bot.assets.Asset
import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFile
import gg.aquatic.bot.assets.AssetKind
import gg.aquatic.bot.assets.AssetUpload
import gg.aquatic.bot.assets.AssetUploadState
import gg.aquatic.bot.assets.StaffAsset
import gg.aquatic.bot.assets.grant.AssetGrant
import gg.aquatic.bot.assets.grant.GrantSource
import gg.aquatic.bot.assets.storage.UploadTarget
import gg.aquatic.bot.assets.unlock.ReviewCheck
import gg.aquatic.bot.assets.unlock.ReviewCheckOutcome
import java.net.URI
import gg.aquatic.bot.api.read.CatalogCache
import gg.aquatic.bot.api.read.ProductJson
import gg.aquatic.bot.api.read.PublicProductRoutes
import gg.aquatic.bot.api.read.PublicReviewRoutes
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.staff.AssetAdminJson
import gg.aquatic.bot.api.staff.AssetAdminRoutes
import gg.aquatic.bot.api.staff.AssetAdminServices
import gg.aquatic.bot.api.staff.AuditRoutes
import gg.aquatic.bot.api.read.ReviewJson
import gg.aquatic.bot.api.staff.MemberSearchRoutes
import gg.aquatic.bot.api.staff.PunishmentRoutes
import gg.aquatic.bot.api.staff.ReviewAdminJson
import gg.aquatic.bot.api.staff.ReviewAdminRoutes
import gg.aquatic.bot.api.staff.StaffJson
import gg.aquatic.bot.api.staff.StaffListRoutes
import gg.aquatic.bot.api.staff.TicketQueueRoutes
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.app.ServiceRoutes
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.lookup.ActivePunishmentRow
import gg.aquatic.bot.lookup.LicenseDetail
import gg.aquatic.bot.lookup.LicenseRow
import gg.aquatic.bot.lookup.MemberMatch
import gg.aquatic.bot.lookup.MemberSearch
import gg.aquatic.bot.lookup.Page
import gg.aquatic.bot.lookup.SubuserRow
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditSlice
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.discord.ModerationResult
import gg.aquatic.bot.lookup.PunishmentHistory
import gg.aquatic.bot.punishment.Punishment
import gg.aquatic.bot.punishment.PunishmentEndKind
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.reviews.ModerationMark
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewProduct
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.importing.ImportProblem
import gg.aquatic.bot.reviews.importing.ImportRow
import gg.aquatic.bot.reviews.importing.ReviewImportResult
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewSearch
import gg.aquatic.bot.reviews.store.ReviewCursor
import gg.aquatic.bot.reviews.store.ReviewStore
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.TicketPage
import gg.aquatic.bot.ticket.TicketQueue
import gg.aquatic.bot.ticket.TicketPriority
import gg.aquatic.bot.ticket.TicketStatus
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.mockk.coEvery
import io.mockk.mockk
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.MarketplaceVersionView
import gg.aquatic.bot.product.ProductView
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
        listOf(
            MarketplaceVersionView(
                Marketplace.POLYMART, "2.1", Instant.EPOCH, "https://polymart.org/resource/2", Instant.EPOCH, false,
            ),
        ),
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
        mockk<TicketQueue>(),
        mockk<PunishmentService>(),
        mockk<MemberStandings>(),
        mockk<AuditQuery>(),
        mockk<StaffLists>(),
        mockk<ReviewSearch>(),
        mockk<ReviewModeration>(),
        mockk<ReviewImporter>(),
        mockk<MemberSearch>(),
        mockk<ProductCatalog>(),
        RejectionAudit(RecordingAuditTrail(), MutableClock()),
        RecordingAuditTrail(),
        null,
        AssetAdminServices(mockk(), mockk(), mockk(), mockk(), 1L),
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

    private fun property(schema: String, field: String): JsonObject =
        schemaProperties(schema).getValue("properties").jsonObject.getValue(field).jsonObject

    private fun referencedSchema(schema: String, field: String): JsonObject =
        schemaProperties(property(schema, field).getValue("\$ref").jsonPrimitive.content.removePrefix("#/components/schemas/"))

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
                with(PublicReviewRoutes(mockk<ReviewStore>(), mockk<ProductCatalog>(), guard)) { install() }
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
        assertEquals(wire.keys - "marketplaceVersions", requiredNames("Product"))
        assertEquals(wire.getValue("marketplaceVersions").jsonArray.single().jsonObject.keys, propertyNames("MarketplaceVersion"))
        assertEquals(propertyNames("MarketplaceVersion"), requiredNames("MarketplaceVersion"))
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
    fun `the ticket queue schemas match the request fields and the wire format, all rendered keys required`() {
        val entry = TicketPage.Entry(
            9, TicketStatus.OPEN, ref, 3, TicketPage.Member(5, "Sam"), TicketPage.Member(6, null), Instant.EPOCH, Instant.EPOCH, 42,
        )
        val wire = StaffJson.ticketPage(TicketPage(listOf(entry), 9), 77)
        val row = wire.getValue("tickets").jsonArray.single().jsonObject
        val member = row.getValue("opener").jsonObject

        assertEquals(TicketQueueRoutes.FIELDS, propertyNames("TicketSearchRequest"))
        assertEquals(wire.keys, propertyNames("TicketPage"))
        assertEquals(wire.keys, requiredNames("TicketPage"))
        assertEquals(row.keys, propertyNames("TicketRow"))
        assertEquals(row.keys, requiredNames("TicketRow"))
        assertEquals(member.keys, propertyNames("TicketMember"))
        assertEquals(member.keys, requiredNames("TicketMember"))
        for ((schema, expected) in listOf("TicketSearchRequest" to listOf("open", "closed", "any"), "TicketRow" to listOf("open", "closed"))) {
            assertEquals(expected, property(schema, "state").getValue("enum").jsonArray.map { it.jsonPrimitive.content }, schema)
        }
    }

    @Test
    fun `the member search schemas match the request field and the wire format, all rendered keys required`() {
        val wire = StaffJson.memberMatches(listOf(MemberMatch(5, "Sam", "https://cdn.example/a.png", Instant.EPOCH)))
        val member = wire.getValue("members").jsonArray.single().jsonObject

        assertEquals(MemberSearchRoutes.FIELDS, propertyNames("MemberSearchRequest"))
        assertEquals(MemberSearchRoutes.FIELDS, requiredNames("MemberSearchRequest"))
        assertEquals(wire.keys, propertyNames("MemberSearchPage"))
        assertEquals(wire.keys, requiredNames("MemberSearchPage"))
        assertEquals(member.keys, propertyNames("MemberMatch"))
        assertEquals(member.keys, requiredNames("MemberMatch"))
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
    fun `a global punishment has a nullable product with the same fields as a license product`() {
        val global = profile.copy(punishments = listOf(profile.punishments.single().copy(product = null)))
        val past = PunishmentHistory.Past(3, PunishmentType.WARN, null, Instant.EPOCH, null, null, null)
        val history = StaffJson.punishmentHistory(PunishmentHistory(1, listOf(past), 0))

        assertEquals(JsonNull, StaffJson.profile(global).getValue("punishments").jsonArray.single().jsonObject.getValue("product"))
        assertEquals(JsonNull, history.getValue("punishments").jsonArray.single().jsonObject.getValue("product"))
        for (schema in listOf("LicensePunishment", "PunishmentPast")) {
            val product = referencedSchema(schema, "product")
            assertEquals(JsonPrimitive(true), product["nullable"], schema)
            assertEquals(schemaProperties("LicenseProduct"), JsonObject(product - "nullable" - "description"), schema)
        }
    }

    @Test
    fun `the license source and status enums cover the values returned to staff`() {
        for (schema in listOf("LicenseHeld", "AdminLicense")) {
            assertEnum(schema, "source", LicenseSource.entries)
            assertEnum(schema, "status", LicenseStatus.entries)
        }
        assertEnum("LicenseGrant", "status", listOf(SubuserStatus.PENDING, SubuserStatus.ACTIVE))
        assertEnum("LicenseTicket", "status", TicketStatus.entries)
    }

    @Test
    fun `the end kind enum also accepts null while a punishment is active`() {
        for (schema in listOf("PunishmentPast", "PunishmentRecord")) {
            assertEquals(JsonPrimitive(true), property(schema, "endKind")["nullable"], schema)
            assertEnum(schema, "endKind", PunishmentEndKind.entries + null)
        }
    }

    private fun assertEnum(schema: String, field: String, values: List<Enum<*>?>) {
        val declared = property(schema, field)
        assertEquals(JsonPrimitive("string"), declared["type"], "$schema.$field")
        assertEquals(values.map { JsonPrimitive(it?.name) }.toSet(), declared.getValue("enum").jsonArray.toSet(), "$schema.$field")
    }

    private fun auditEntry(id: Long, actor: Actor?, target: AuditTarget) =
        AuditEntry(id, OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC), actor, AuditAction("punishment.create"), target, null, "a reason", null, null)

    @Test
    fun `the punishment schemas have exactly the properties the punishment wire format has, all of them required`() {
        val past = PunishmentHistory.Past(3, PunishmentType.MUTE, ref, Instant.EPOCH, null, null, null)
        val history = StaffJson.punishmentHistory(PunishmentHistory(1, listOf(past), 0))
        val punishment = Punishment(3, 1, PunishmentType.MUTE, 7, Instant.EPOCH, null, null, null)
        val result = StaffJson.punished(punishment, 0, ModerationResult.Applied)

        val shapes = mapOf(
            "PunishmentHistory" to history,
            "PunishmentPast" to history.getValue("punishments").jsonArray.single().jsonObject,
            "PunishmentResult" to result,
            "PunishmentRecord" to result.getValue("punishment").jsonObject,
            "DiscordTimeout" to result.getValue("discord").jsonObject,
            "PaymentAdded" to StaffJson.paymentAdded(3),
        )
        for ((schema, json) in shapes) {
            assertEquals(json.keys, propertyNames(schema), schema)
            assertEquals(json.keys, requiredNames(schema), schema)
        }
    }

    @Test
    fun `the audit page schemas cover every property of every actor and target shape`() {
        val slice = AuditSlice(
            listOf(
                auditEntry(5, Actor.Staff(1), AuditTarget(AuditTargetKind.PRODUCT, 7)),
                auditEntry(4, Actor.System("chargeback"), AuditTarget(AuditTargetKind.LICENSE, 2)),
                auditEntry(3, null, AuditTarget(AuditTargetKind.USER, 9)),
                auditEntry(2, null, AuditTarget(AuditTargetKind.ACCESS, 0)),
                auditEntry(1, null, AuditTarget(AuditTargetKind.REVIEW, 41)),
                auditEntry(0, null, AuditTarget(AuditTargetKind.ASSET, 12)),
            ),
            mapOf(9L to 1L),
            mapOf(7L to "aqua"),
            2,
        )
        val page = StaffJson.auditSlice(slice)
        val rows = page.getValue("entries").jsonArray.map { it.jsonObject }
        val actors = rows.mapNotNull { (it.getValue("actor") as? JsonObject) }
        val targets = rows.map { it.getValue("target").jsonObject }

        assertEquals(page.keys, propertyNames("AuditPage"))
        assertEquals(page.keys, requiredNames("AuditPage"))
        assertEquals(rows.first().keys, propertyNames("AuditRow"))
        assertEquals(rows.first().keys, requiredNames("AuditRow"))
        assertEquals(JsonNull, rows.last().getValue("actor"))
        val actor = referencedSchema("AuditRow", "actor")
        assertEquals(JsonPrimitive("object"), actor["type"])
        assertEquals(JsonPrimitive(true), actor["nullable"])
        assertEquals(actors.flatMap { it.keys }.toSet(), propertyNames("AuditActor"))
        assertEquals(setOf("kind"), requiredNames("AuditActor"))
        assertEquals(targets.flatMap { it.keys }.toSet(), propertyNames("AuditTarget"))
        assertEquals(setOf("kind"), requiredNames("AuditTarget"))
        assertEnum("AuditTarget", "kind", AuditTargetKind.entries)
        assertEquals(JsonPrimitive("41"), targets.first { "reviewId" in it }.getValue("reviewId"))
        assertEquals(JsonPrimitive("12"), targets.last().getValue("assetId"))
    }

    @Test
    fun `the audit search request schema lists exactly the fields the route reads`() {
        assertEquals(AuditRoutes.FIELDS, propertyNames("AuditSearchRequest"))
        assertEquals(PunishmentRoutes.PUNISH_FIELDS + WriteBody.REASON, propertyNames("PunishRequest"))
        assertEquals(PunishmentRoutes.PARDON_FIELDS + WriteBody.REASON, propertyNames("PardonRequest"))
    }

    private val posted = Instant.parse("2026-03-01T10:00:00Z")
    private val aquaReviews = ReviewProduct(7, "aqua", "Aqua")

    private fun rated(state: ReviewState = ReviewState.VISIBLE, mark: ModerationMark? = null) = Review(
        41, ReviewOrigin.MARKETPLACE, Marketplace.BUILTBYBIT, "ref-secret", aquaReviews, 5, "Great plugin", "Kara", posted, posted,
        "https://example.com/review", true, state, mark, true, posted,
    )

    private fun bare(text: String?) = Review(
        42, ReviewOrigin.IMPORTED, null, null, null, null, text, null, null, posted, null, false, ReviewState.VISIBLE, null, false, posted,
    )

    private fun isNullable(schema: String, field: String): Boolean {
        val declared = property(schema, field)
        val target = declared["\$ref"]?.let { schemaProperties(it.jsonPrimitive.content.removePrefix("#/components/schemas/")) } ?: declared
        return target["nullable"] == JsonPrimitive(true)
    }

    private fun assertShape(schema: String, json: JsonObject) {
        assertEquals(json.keys, propertyNames(schema), schema)
        assertEquals(json.keys, requiredNames(schema), schema)
        for ((field, value) in json) {
            if (value == JsonNull) assertEquals(true, isNullable(schema, field), "$schema.$field is null on the wire but not nullable")
        }
    }

    @Test
    fun `the public review pages match their schemas, headers and nullability`() = testApplication {
        val store = mockk<ReviewStore>()
        val catalog = mockk<ProductCatalog>()
        val stamp = OffsetDateTime.parse("2026-01-01T00:00:00Z")
        coEvery { store.publicPage(any(), any(), any()) } returns ReviewPage(listOf(rated(), bare("Fine")), ReviewCursor(posted, 41))
        coEvery { store.aggregate(any()) } returns ReviewAggregate(2, 1, mapOf(5 to 1))
        coEvery { store.aggregatesByProduct() } returns mapOf(aquaReviews to ReviewAggregate(2, 1, mapOf(5 to 1)))
        coEvery { catalog.admin("aqua") } returns Product(7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE, stamp, stamp, emptyList())
        val guard = ApiRateGuard(MutableClock(), trustProxy = false, perClient = 10, total = 10)
        application { routing { with(PublicReviewRoutes(store, catalog, guard)) { install() } } }

        val all = client.get(ApiEndpoint.LIST_REVIEWS.path)
        val one = client.get("/api/v1/products/aqua/reviews")
        val page = Json.parseToJsonElement(all.bodyAsText()).jsonObject
        val product = Json.parseToJsonElement(one.bodyAsText()).jsonObject

        assertShape("ReviewPage", page)
        assertShape("ProductReviewPage", product)
        assertShape("ReviewProduct", product.getValue("product").jsonObject)
        assertShape("ReviewProductAggregate", page.getValue("products").jsonArray.single().jsonObject)
        for (review in page.getValue("reviews").jsonArray.map { it.jsonObject }) assertShape("Review", review)
        val aggregate = page.getValue("aggregate").jsonObject
        assertShape("ReviewAggregate", aggregate)
        assertEquals(JsonPrimitive("number"), property("ReviewAggregate", "average")["type"])
        assertEquals(false, aggregate.getValue("average").jsonPrimitive.isString)
        assertEquals(setOf("1", "2", "3", "4", "5"), aggregate.getValue("stars").jsonObject.keys)
        assertEquals(setOf("1", "2", "3", "4", "5"), property("ReviewAggregate", "stars").getValue("properties").jsonObject.keys)
        assertEquals(true, isNullable("ReviewAggregate", "average"))
        val review = page.getValue("reviews").jsonArray.first().jsonObject
        assertEquals(Marketplace.entries.map { it.name.lowercase() }.toSet(), property("Review", "marketplace").getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(JsonPrimitive("builtbybit"), review.getValue("marketplace"))
        assertEquals(ReviewOrigin.entries.map { JsonPrimitive(it.name) }.toSet(), property("Review", "origin").getValue("enum").jsonArray.toSet())

        val cache = spec.getValue("components").jsonObject.getValue("headers").jsonObject.getValue("ReviewCacheControl").jsonObject
        assertEquals(cache.getValue("description").jsonPrimitive.content, all.headers[HttpHeaders.CacheControl])
        assertEquals(cache.getValue("description").jsonPrimitive.content, one.headers[HttpHeaders.CacheControl])
        for (path in listOf("/api/v1/reviews", "/api/v1/products/{slug}/reviews")) {
            val responses = spec.getValue("paths").jsonObject.getValue(path).jsonObject.getValue("get").jsonObject.getValue("responses").jsonObject
            assertEquals(setOf("ETag", "Cache-Control"), responses.getValue("200").jsonObject.getValue("headers").jsonObject.keys, path)
            assertEquals(true, "304" in responses, path)
            assertEquals(true, "429" in responses, path)
        }
    }

    @Test
    fun `the staff review schemas have exactly the properties the staff wire format has and are nullable where it holds null`() {
        val mark = ModerationMark(posted, null, "spam")
        val full = ReviewAdminJson.review(rated(ReviewState.HIDDEN, mark))
        val pending = ReviewAdminJson.review(bare(null))
        val deleted = ReviewAdminJson.deleted(41, false)
        val imported = ReviewAdminJson.imported(listOf(ReviewImportResult.Row(1, ReviewImportResult.Status.CREATED, 41)))
        val invalid = ReviewAdminJson.invalidRows(listOf(ImportProblem(null, null, "must be 3 to 500 characters of text")))

        assertShape("AdminReview", full)
        assertShape("AdminReview", pending)
        assertShape("ReviewModerationMark", full.getValue("moderation").jsonObject)
        assertShape("AdminReviewPage", ReviewAdminJson.page(ReviewPage(listOf(rated()), null)))
        assertShape("ReviewDeleted", deleted)
        assertShape("ReviewImportResult", imported)
        assertShape("ReviewImportRowResult", imported.getValue("rows").jsonArray.single().jsonObject)
        assertShape("InvalidRows", invalid)
        assertShape("ReviewImportProblem", invalid.getValue("problems").jsonArray.single().jsonObject)
        assertEquals(true, isNullable("AdminReview", "text"))
        assertEquals(JsonNull, ReviewJson.review(bare("x")).getValue("author"))
        assertEnum("AdminReview", "state", ReviewState.entries)
        assertEnum("AdminReview", "origin", ReviewOrigin.entries)
        assertEnum("ReviewDeleted", "state", listOf(ReviewState.DELETED))
        assertEquals(
            ReviewImportResult.Status.entries.map { JsonPrimitive(it.name.lowercase()) }.toSet(),
            property("ReviewImportRowResult", "status").getValue("enum").jsonArray.toSet(),
        )
        assertEquals(JsonArray(listOf(invalid.getValue("error"))), property("InvalidRows", "error").getValue("enum"))
        assertEquals(JsonPrimitive(ApiError.INVALID_ROWS.code), invalid.getValue("error"))
    }

    @Test
    fun `the review request schemas list exactly the fields the routes read`() {
        assertEquals(ReviewAdminRoutes.FIELDS, propertyNames("ReviewSearchRequest"))
        assertEnum("ReviewSearchRequest", "state", ReviewState.entries)
        assertEnum("ReviewSearchRequest", "origin", ReviewOrigin.entries)
        assertEquals(ImportRow.KEYS.toSet(), propertyNames("ReviewImportRow"))
        assertEquals(ImportRow.REQUIRED.toSet(), requiredNames("ReviewImportRow"))
        assertEquals(setOf("reason", "rows", "csv"), propertyNames("ReviewImportRequest"))
        assertEquals(setOf("reason"), requiredNames("ReviewImportRequest"))
    }

    @Test
    fun `the review errors sit on the responses with the status the API sends, and the permission is named`() {
        val responses = spec.getValue("components").jsonObject.getValue("responses").jsonObject
        fun documented(path: String, method: String, error: ApiError): String {
            val declared = spec.getValue("paths").jsonObject.getValue(path).jsonObject.getValue(method).jsonObject
                .getValue("responses").jsonObject.getValue(error.status.value.toString()).jsonObject
            val resolved = declared["\$ref"]?.let { responses.getValue(it.jsonPrimitive.content.removePrefix("#/components/responses/")) } ?: declared
            return resolved.toString()
        }

        val sent = listOf(
            Triple("/api/v1/admin/reviews/{reviewId}/hide", "post", ApiError.REVIEW_DELETED),
            Triple("/api/v1/admin/reviews/{reviewId}/restore", "post", ApiError.REVIEW_DELETED),
            Triple("/api/v1/admin/reviews/{reviewId}", "delete", ApiError.REVIEW_VISIBLE),
            Triple("/api/v1/admin/reviews/import", "post", ApiError.INVALID_ROWS),
            Triple("/api/v1/admin/reviews/import", "post", ApiError.PAYLOAD_TOO_LARGE),
            Triple("/api/v1/admin/reviews/search", "post", ApiError.NOT_FOUND),
        )
        for ((path, method, error) in sent) {
            assertEquals(true, error.code in documented(path, method, error), "$method $path ${error.code}")
        }
        assertEquals(true, Permission.REVIEWS_MODERATE.key in responses.getValue("Forbidden").jsonObject.getValue("description").jsonPrimitive.content)
    }

    @Test
    fun `the asset request schemas list exactly the fields the routes read`() {
        assertEquals(AssetAdminRoutes.SEARCH_ASSETS_FIELDS, propertyNames("AssetSearchRequest"))
        assertEquals(AssetAdminRoutes.CREATE_FIELDS + WriteBody.REASON, propertyNames("AssetCreateRequest"))
        assertEquals(AssetAdminRoutes.UPDATE_FIELDS + WriteBody.REASON, propertyNames("AssetUpdateRequest"))
        assertEquals(AssetAdminRoutes.UPLOAD_FIELDS, propertyNames("AssetUploadRequest"))
        assertEquals(AssetAdminRoutes.SEARCH_GRANTS_FIELDS, propertyNames("AssetGrantSearchRequest"))
        assertEquals(AssetAdminRoutes.GRANT_FIELDS + WriteBody.REASON, propertyNames("AssetGrantRequest"))
        assertEquals(AssetAdminRoutes.SEARCH_CHECKS_FIELDS, propertyNames("AssetReviewCheckSearchRequest"))
        assertEquals(setOf(WriteBody.REASON), propertyNames("ReasonOnly"))
        assertEnum("AssetSearchRequest", "kind", AssetKind.entries)
        assertEnum("AssetSearchRequest", "access", AssetAccess.entries)
        assertEnum("AssetCreateRequest", "kind", AssetKind.entries)
        assertEnum("AssetCreateRequest", "access", AssetAccess.entries)
        assertEnum("AssetCreateRequest", "unlockMarketplace", Marketplace.entries)
        assertEnum("AssetUpdateRequest", "kind", AssetKind.entries)
        assertEnum("AssetUpdateRequest", "access", AssetAccess.entries)
        assertEnum("AssetUpdateRequest", "unlockMarketplace", Marketplace.entries)
    }

    @Test
    fun `the asset schemas have exactly the keys the rendered answers have, all required, null only where nullable`() {
        val at = Instant.parse("2026-01-01T00:00:00Z")
        val file = AssetFile("key/secret", "pack.zip", 10, "a".repeat(64))
        val asset = Asset(5, 7, "Pack", "Text", "1.0", AssetKind.CONFIG, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT, file, 3, null, at, at)
        val bare = asset.copy(access = AssetAccess.OPEN, unlockMarketplace = null, file = null)
        val grant = AssetGrant(9, 1234, 7, null, GrantSource.STAFF, null, at, "Reason text", null)
        val automatic = grant.copy(assetId = 5, source = GrantSource.MARKETPLACE_REVIEW, reason = null)
        val products = mapOf(7L to "aqua")
        val check = ReviewCheck(1234, 7, Marketplace.BUILTBYBIT, ReviewCheckOutcome.NOT_REVIEWED, at)

        val page = AssetAdminJson.assetPage(listOf(StaffAsset(asset, 2), StaffAsset(bare, 0)), products, 5)
        assertShape("AssetPage", page)
        for (item in page.getValue("assets").jsonArray.map { it.jsonObject }) assertShape("Asset", item)
        assertShape("AssetFile", page.getValue("assets").jsonArray.first().jsonObject.getValue("file").jsonObject)
        assertEquals(true, isNullable("AssetPage", "nextCursor"))
        assertShape("AssetGrantPage", AssetAdminJson.grantPage(listOf(grant, automatic), products, mapOf(automatic.id to check), null))
        assertShape("AssetGrant", AssetAdminJson.grant(grant, "aqua", null))
        val checked = AssetAdminJson.grant(automatic, "aqua", check)
        assertShape("AssetGrant", checked)
        assertEquals(true, isNullable("AssetGrant", "lastReviewCheck"))
        assertShape("AssetLastReviewCheck", checked.getValue("lastReviewCheck").jsonObject)
        val checks = AssetAdminJson.reviewCheckPage(listOf(check), products, 1)
        assertShape("AssetReviewCheckPage", checks)
        assertShape("AssetReviewCheck", checks.getValue("checks").jsonArray.first().jsonObject)
        assertEquals(true, isNullable("AssetReviewCheckPage", "nextCursor"))
        val upload = AssetAdminJson.upload(
            AssetUpload(3, 5, "key", "pack.zip", 10, "a".repeat(64), "application/octet-stream", AssetUploadState.PENDING, at),
            UploadTarget(URI.create("https://store.example/key"), mapOf("x-amz-content-sha256" to "a"), at),
        )
        assertShape("AssetUpload", upload)
        assertEnum("Asset", "kind", AssetKind.entries)
        assertEnum("Asset", "access", AssetAccess.entries)
        assertEnum("Asset", "unlockMarketplace", Marketplace.entries)
        assertEnum("AssetGrant", "source", GrantSource.entries)
        assertEnum("AssetReviewCheck", "outcome", ReviewCheckOutcome.entries)
        assertEnum("AssetLastReviewCheck", "outcome", ReviewCheckOutcome.entries)
        assertEnum("AssetReviewCheck", "marketplace", Marketplace.entries)
        assertEnum("AssetLastReviewCheck", "marketplace", Marketplace.entries)
    }

    @Test
    fun `the asset errors sit on the responses with the status the API sends, and the permissions are named`() {
        val responses = spec.getValue("components").jsonObject.getValue("responses").jsonObject
        fun documented(path: String, error: ApiError): String {
            val declared = spec.getValue("paths").jsonObject.getValue(path).jsonObject.getValue("post").jsonObject
                .getValue("responses").jsonObject.getValue(error.status.value.toString()).jsonObject
            val resolved = declared["\$ref"]?.let { responses.getValue(it.jsonPrimitive.content.removePrefix("#/components/responses/")) } ?: declared
            return resolved.toString()
        }

        val sent = listOf(
            "/api/v1/admin/assets/{assetId}" to ApiError.NOTHING_TO_CHANGE,
            "/api/v1/admin/assets/{assetId}/archive" to ApiError.ALREADY_ARCHIVED,
            "/api/v1/admin/assets/{assetId}/restore" to ApiError.NOTHING_TO_CHANGE,
            "/api/v1/admin/assets/{assetId}/upload" to ApiError.ALREADY_ARCHIVED,
            "/api/v1/admin/assets/{assetId}/uploads/{uploadId}/complete" to ApiError.FILE_MISMATCH,
            "/api/v1/admin/assets/{assetId}/uploads/{uploadId}/complete" to ApiError.FILE_MISSING,
            "/api/v1/admin/assets/{assetId}/uploads/{uploadId}/complete" to ApiError.UPLOAD_EXPIRED,
            "/api/v1/admin/assets/{assetId}/uploads/{uploadId}/complete" to ApiError.NOTHING_TO_CHANGE,
            "/api/v1/admin/asset-grants" to ApiError.ALREADY_GRANTING,
            "/api/v1/admin/asset-grants/{grantId}/revoke" to ApiError.NOTHING_TO_REVOKE,
            "/api/v1/admin/assets/search" to ApiError.NOT_FOUND,
            "/api/v1/admin/asset-review-checks/search" to ApiError.NOT_FOUND,
            "/api/v1/admin/assets/{assetId}/upload" to ApiError.UNAVAILABLE,
        )
        for ((path, error) in sent) {
            assertEquals(true, error.code in documented(path, error), "$path ${error.code}")
        }
        val forbidden = responses.getValue("Forbidden").jsonObject.getValue("description").jsonPrimitive.content
        assertEquals(true, Permission.ASSETS_READ.key in forbidden)
        assertEquals(true, Permission.ASSETS_MANAGE.key in forbidden)
    }

    @Test
    fun `the staff list request schemas list exactly the fields the routes read`() {
        assertEquals(StaffListRoutes.FIELDS_LICENSES, propertyNames("LicenseSearchRequest"))
        assertEquals(StaffListRoutes.FIELDS_SUBUSERS, propertyNames("SubuserSearchRequest"))
        assertEquals(StaffListRoutes.FIELDS_PUNISHMENTS, propertyNames("ActivePunishmentSearchRequest"))
    }

    @Test
    fun `the staff list page schemas have exactly the keys the rendered pages have, all required`() {
        val licenses = StaffJson.licensePage(
            Page(listOf(LicenseRow(1, null, ref, LicenseSource.MANUAL, LicenseStatus.ACTIVE, LicenseState.ACTIVE, false, null, 2)), "n:1"),
        )
        val grants = StaffJson.subuserPage(
            Page(listOf(SubuserRow(1, 2, ref, null, 3, SubuserStatus.PENDING, Instant.EPOCH)), "1"),
        )
        val punishments = StaffJson.activePunishmentPage(
            Page(
                listOf(
                    ActivePunishmentRow(1, PunishmentType.WARN, null, null, null, null, Instant.EPOCH, null),
                    ActivePunishmentRow(2, PunishmentType.MUTE, 5, ref, "spam", Actor.Staff(9), Instant.EPOCH, Instant.EPOCH),
                ),
                null,
            ),
        )
        val license = licenses.getValue("licenses").jsonArray.single().jsonObject
        val grant = grants.getValue("grants").jsonArray.single().jsonObject
        val rows = punishments.getValue("punishments").jsonArray.map { it.jsonObject }

        assertEquals(licenses.keys, propertyNames("LicensePage"))
        assertEquals(licenses.keys, requiredNames("LicensePage"))
        assertEquals(license.keys, propertyNames("LicenseRow"))
        assertEquals(license.keys, requiredNames("LicenseRow"))
        assertEquals(grants.keys, propertyNames("SubuserPage"))
        assertEquals(grants.keys, requiredNames("SubuserPage"))
        assertEquals(grant.keys, propertyNames("SubuserRow"))
        assertEquals(grant.keys, requiredNames("SubuserRow"))
        assertEquals(punishments.keys, propertyNames("ActivePunishmentPage"))
        assertEquals(punishments.keys, requiredNames("ActivePunishmentPage"))
        assertEquals(rows.first().keys, propertyNames("ActivePunishmentRow"))
        assertEquals(rows.first().keys, requiredNames("ActivePunishmentRow"))
        assertEquals(JsonNull, rows.first().getValue("reason"))
        assertEquals(JsonNull, rows.first().getValue("issuer"))
        assertEquals(JsonNull, rows.first().getValue("product"))
        assertEquals(JsonNull, license.getValue("holderId"))
        assertEquals(JsonNull, license.getValue("expiresAt"))
        assertEquals(setOf("kind", "userId"), rows.last().getValue("issuer").jsonObject.keys)
        for (field in listOf("holderId", "expiresAt")) {
            assertEquals(JsonPrimitive(true), property("LicenseRow", field)["nullable"], field)
        }
        for (field in listOf("reason", "memberId", "expiresAt")) {
            assertEquals(JsonPrimitive(true), property("ActivePunishmentRow", field)["nullable"], field)
        }
        assertEquals(JsonPrimitive(true), property("SubuserRow", "holderId")["nullable"])
        assertEquals(JsonPrimitive(true), referencedSchema("ActivePunishmentRow", "issuer")["nullable"])
        assertEquals(JsonPrimitive(true), referencedSchema("ActivePunishmentRow", "product")["nullable"])
    }

    @Test
    fun `the enums of the staff list schemas cover the Kotlin enums`() {
        fun values(schema: String, field: String): Set<String> =
            property(schema, field).getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet()

        assertEquals(LicenseState.entries.map { it.name.lowercase() }.toSet(), values("LicenseRow", "state"))
        assertEquals(LicenseStatus.entries.map { it.name }.toSet(), values("LicenseRow", "status"))
        assertEquals(LicenseSource.entries.map { it.name }.toSet(), values("LicenseRow", "source"))
        assertEquals(PunishmentType.entries.map { it.name }.toSet(), values("ActivePunishmentRow", "type"))
        assertEquals((SubuserStatus.entries - SubuserStatus.ENDED).map { it.name }.toSet(), values("SubuserRow", "status"))
        assertEquals(setOf("newest", "expiry"), values("LicenseSearchRequest", "sort"))
    }

    @Test
    fun `the staff list operations document the limit refusal and the unknown product`() {
        val paths = spec.getValue("paths").jsonObject
        val responses = { path: String ->
            paths.getValue(path).jsonObject.getValue("post").jsonObject.getValue("responses").jsonObject
        }
        val summary = { path: String ->
            paths.getValue(path).jsonObject.getValue("post").jsonObject.getValue("summary").jsonPrimitive.content
        }

        for (endpoint in listOf(ApiEndpoint.SEARCH_LICENSES, ApiEndpoint.SEARCH_SUBUSERS, ApiEndpoint.SEARCH_PUNISHMENTS)) {
            assertEquals(true, "limit_exceeded" in summary(endpoint.path), endpoint.path)
            assertEquals(true, "400" in responses(endpoint.path), endpoint.path)
            assertEquals(true, "403" in responses(endpoint.path), endpoint.path)
        }
        assertEquals(true, "404" in responses(ApiEndpoint.SEARCH_LICENSES.path))
        assertEquals(true, "404" in responses(ApiEndpoint.SEARCH_SUBUSERS.path))
        assertEquals(true, ApiError.NOT_FOUND.code in spec.toString())
    }

    @Test
    fun `the documented internal error matches a failed catalog request`() = testApplication {
        val guard = ApiRateGuard(MutableClock(), trustProxy = false, perClient = 10, total = 10)
        val cache = CatalogCache(MutableClock()) { error("database unavailable") }
        application { routing { with(PublicProductRoutes(cache, guard)) { install() } } }

        val response = client.get(ApiEndpoint.LIST_PRODUCTS.path)
        val internal = spec.getValue("components").jsonObject.getValue("responses").jsonObject.getValue("Internal").jsonObject
        val media = internal.getValue("content").jsonObject.getValue("application/json").jsonObject

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("#/components/schemas/Error", media.getValue("schema").jsonObject.getValue("\$ref").jsonPrimitive.content)
        assertEquals(setOf("error"), requiredNames("Error"))
        assertEquals(Json.parseToJsonElement(response.bodyAsText()), media["example"])
    }

    @Test
    fun `the error codes of the staff routes are all documented`() {
        val documented = spec.toString()

        val codes = listOf(
            ApiError.SELF_ACTION,
            ApiError.ALREADY_GRANTING,
            ApiError.NOTHING_TO_REVOKE,
            ApiError.NO_LICENSE,
            ApiError.NO_EXPIRY,
            ApiError.NOT_SUBUSER,
            ApiError.ALREADY_ACTIVE,
            ApiError.NOT_ACTIVE,
            ApiError.PROTECTED_MEMBER,
            ApiError.OUTRANKED,
            ApiError.NOT_IN_GUILD,
            ApiError.LISTING_MISSING,
            ApiError.UNAVAILABLE,
            ApiError.RATE_LIMITED,
            ApiError.REVIEW_VISIBLE,
            ApiError.REVIEW_DELETED,
            ApiError.INVALID_ROWS,
            ApiError.FILE_MISMATCH,
            ApiError.FILE_MISSING,
        )
        for (error in codes) {
            assertEquals(true, error.code in documented, error.code)
        }
    }
}
