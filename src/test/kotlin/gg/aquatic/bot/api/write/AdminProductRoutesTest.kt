package gg.aquatic.bot.api.write

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductError
import gg.aquatic.bot.product.ProductPatch
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AdminProductRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val secret = "0123456789abcdef0123456789abcdef".toByteArray()
    private val trail = RecordingAuditTrail()
    private val service = mockk<ProductService>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(MANAGER_ROLE))
    private var askedAbout: Long? = null

    private val product = Product(
        1, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )

    private fun ApplicationTestBuilder.serve(audit: StaffAuditTrail = trail, total: Int = ApiRateGuard.WRITE_TOTAL) {
        val routes = AdminProductRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to secret)), clock),
            ReplayGuard(clock),
            StaffDirectory { userId ->
                askedAbout = userId
                roles
            },
            RolePermissions(mapOf(MANAGER_ROLE to setOf(Permission.PRODUCTS_MANAGE), VIEWER_ROLE to setOf(Permission.DASHBOARD_VIEW))),
            service,
            RejectionAudit(audit, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.WRITE_PER_CLIENT, total = total),
        )
        application { routing { with(routes) { install() } } }
    }

    private suspend fun ApplicationTestBuilder.call(
        method: HttpMethod,
        path: String,
        body: String,
        actor: Long = STAFF,
        signed: Boolean = true,
        query: String = "",
    ): HttpResponse = client.request(path + query) {
        this.method = method
        setBody(body)
        header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        if (signed) {
            header(RequestSignature.KEY_HEADER, "site")
            header(RequestSignature.TIMESTAMP_HEADER, "1700000000")
            header(RequestSignature.ACTOR_HEADER, actor.toString())
            header(
                RequestSignature.SIGNATURE_HEADER,
                RequestSignature.sign(secret, "1700000000", method.value, path, actor.toString(), body.toByteArray()),
            )
        }
    }

    private suspend fun noWrites() {
        coVerify(exactly = 0) { service.create(any(), any(), any()) }
        coVerify(exactly = 0) { service.update(any(), any(), any(), any()) }
        coVerify(exactly = 0) { service.archive(any(), any(), any()) }
    }

    @Test
    fun `an unsigned call is 401, audited as rejected without an actor, and writes nothing`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, CREATE, CREATE_BODY, signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals("""{"error":"unauthenticated"}""", response.bodyAsText())
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertNull(entry.actorId)
        assertEquals("unknown_key", entry.detail)
        assertNull(askedAbout)
        noWrites()
    }

    @Test
    fun `a signed call from someone without products-manage is 403, audited with the actor, and writes nothing`() = testApplication {
        roles = MemberRoles.Member(setOf(VIEWER_ROLE))
        serve()

        val response = call(HttpMethod.Post, CREATE, CREATE_BODY)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_DENIED, entry.action)
        assertEquals(STAFF, entry.actorId)
        assertEquals("missing_permission", entry.detail)
        noWrites()
    }

    @Test
    fun `a signed call naming someone who is not on the server is 403`() = testApplication {
        roles = MemberRoles.NotMember
        serve()

        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Post, CREATE, CREATE_BODY).status)
        assertEquals("not_staff", trail.events.single().detail)
        noWrites()
    }

    @Test
    fun `when Discord cannot say who the actor is the call is 503 and writes nothing`() = testApplication {
        roles = MemberRoles.Unavailable
        serve()

        val response = call(HttpMethod.Post, CREATE, CREATE_BODY)

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("""{"error":"discord_unavailable"}""", response.bodyAsText())
        assertEquals(STAFF, askedAbout)
        noWrites()
    }

    @Test
    fun `an allowed create reaches the service as the staff member and answers with the public product shape`() = testApplication {
        serve()
        val actor = slot<Actor>()
        val reason = slot<Reason>()
        coEvery { service.create(capture(actor), capture(reason), any()) } returns ProductResult.Ok(product)

        val response = call(HttpMethod.Post, CREATE, CREATE_BODY)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("""{"slug":"aqua","name":"Aqua","versions":{"supported":null,"source":null},"listings":[],"marketplaceVersions":[]}""", response.bodyAsText())
        assertEquals(Actor.Staff(STAFF), actor.captured)
        assertEquals("new product", reason.captured.text)
    }

    @Test
    fun `a patch with null clears the field and a missing field keeps it`() = testApplication {
        serve()
        val patches = mutableListOf<ProductPatch>()
        coEvery { service.update(any(), any(), "aqua", capture(patches)) } returns ProductResult.Ok(product)

        call(HttpMethod.Patch, "$CREATE/aqua", """{"versionSource":null,"reason":"drop the source"}""")
        call(HttpMethod.Patch, "$CREATE/aqua", """{"supportedVersions":"1.20-1.21","reason":"new versions"}""")

        assertEquals(Change.To<String>(null), patches[0].versionSource)
        assertEquals(Change.Keep, patches[0].supportedVersions)
        assertEquals(Change.Keep, patches[1].versionSource)
        assertEquals(Change.To("1.20-1.21"), patches[1].supportedVersions)
        assertNull(patches[0].name)
    }

    @Test
    fun `an unknown field, a missing reason and a wrong type are 400 naming the field`() = testApplication {
        serve()

        val unknown = call(HttpMethod.Post, CREATE, """{"slug":"aqua","name":"Aqua","discordRoleId":5,"reason":"new product"}""")
        val noReason = call(HttpMethod.Post, CREATE, """{"slug":"aqua","name":"Aqua"}""")
        val wrongType = call(HttpMethod.Post, CREATE, """{"slug":"aqua","name":7,"reason":"new product"}""")
        val notObject = call(HttpMethod.Post, CREATE, "[]")

        assertEquals(HttpStatusCode.BadRequest, unknown.status)
        assertEquals("""{"error":"invalid_field","field":"discordRoleId"}""", unknown.bodyAsText())
        assertEquals("""{"error":"invalid_field","field":"reason"}""", noReason.bodyAsText())
        assertEquals("""{"error":"invalid_field","field":"name"}""", wrongType.bodyAsText())
        assertEquals("""{"error":"bad_request"}""", notObject.bodyAsText())
        noWrites()
    }

    @Test
    fun `a rule the registry refuses is invalid_field and a service refusal keeps its own code`() = testApplication {
        serve()
        coEvery { service.create(any(), any(), any()) } returns ProductResult.Rejected(ProductError.SlugTaken("aqua"))

        val badSlug = call(HttpMethod.Post, CREATE, """{"slug":"Bad Slug","name":"Aqua","reason":"new product"}""")
        val taken = call(HttpMethod.Post, CREATE, CREATE_BODY)

        assertEquals("""{"error":"invalid_field","field":"slug"}""", badSlug.bodyAsText())
        assertEquals(HttpStatusCode.Conflict, taken.status)
        assertEquals("""{"error":"slug_taken"}""", taken.bodyAsText())
    }

    @Test
    fun `the same signed call twice is refused the second time as a replay`() = testApplication {
        serve()
        coEvery { service.create(any(), any(), any()) } returns ProductResult.Ok(product)

        val first = call(HttpMethod.Post, CREATE, CREATE_BODY)
        val second = call(HttpMethod.Post, CREATE, CREATE_BODY)

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.Unauthorized, second.status)
        assertEquals("replay", trail.events.single().detail)
        coVerify(exactly = 1) { service.create(any(), any(), any()) }
    }

    @Test
    fun `a body over 16 KiB is 413 before anything is checked`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, CREATE, """{"reason":"${"x".repeat(16 * 1024)}"}""")

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertEquals("payload_too_large", entry.detail)
        noWrites()
    }

    @Test
    fun `a failing audit write does not change the answer to the caller`() = testApplication {
        serve(StaffAuditTrail { error("audit database down") })

        val response = call(HttpMethod.Post, CREATE, CREATE_BODY, signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals("""{"error":"unauthenticated"}""", response.bodyAsText())
    }

    @Test
    fun `the 31st write call from one client in a minute is 429`() = testApplication {
        serve()

        repeat(30) { call(HttpMethod.Post, CREATE, CREATE_BODY, signed = false) }
        val refused = call(HttpMethod.Post, CREATE, CREATE_BODY, signed = false)

        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
    }

    @Test
    fun `unsigned calls never use the total budget, signed calls do and the one past it is 429`() = testApplication {
        serve(total = 2)
        coEvery { service.create(any(), any(), any()) } returns ProductResult.Ok(product)

        repeat(10) { assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Post, CREATE, CREATE_BODY, signed = false).status) }
        val first = call(HttpMethod.Post, CREATE, """{"slug":"aqua-one","name":"Aqua One","reason":"first"}""")
        val second = call(HttpMethod.Post, CREATE, """{"slug":"aqua-two","name":"Aqua Two","reason":"second"}""")
        val third = call(HttpMethod.Post, CREATE, """{"slug":"aqua-three","name":"Aqua Three","reason":"three"}""")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.OK, second.status)
        assertEquals(HttpStatusCode.TooManyRequests, third.status)
        coVerify(exactly = 2) { service.create(any(), any(), any()) }
    }

    @Test
    fun `the audit entry of a refused call names the route, never the path the caller sent`() = testApplication {
        serve()

        call(HttpMethod.Post, "$CREATE/123456789012345678/archive", """{"reason":"x"}""", signed = false)
        roles = MemberRoles.Member(setOf(VIEWER_ROLE))
        call(HttpMethod.Patch, "$CREATE/987654321098765432", """{"name":"X","reason":"x"}""")

        assertEquals(
            listOf("/api/v1/admin/products/{slug}/archive", "/api/v1/admin/products/{slug}"),
            trail.events.map { it.path },
        )
    }

    @Test
    fun `the signed path selects the listing even when the query names another product and marketplace`() = testApplication {
        serve()
        coEvery { service.removeListing(any(), any(), any(), any()) } returns ProductResult.Ok(product)

        val response = call(
            HttpMethod.Delete, "$CREATE/aqua/listings/spigotmc", """{"reason":"gone"}""",
            query = "?slug=old&marketplace=polymart",
        )

        assertEquals(HttpStatusCode.OK, response.status)
        coVerify(exactly = 1) { service.removeListing(Actor.Staff(STAFF), any(), "aqua", Marketplace.SPIGOTMC) }
    }

    @Test
    fun `a signed DELETE with a body and an encoded slug verifies against the path as sent`() = testApplication {
        serve()
        coEvery { service.removeListing(any(), any(), any(), any()) } returns ProductResult.Ok(product)

        val response = call(HttpMethod.Delete, "$CREATE/aqua%2Dcrates/listings/spigotmc", """{"reason":"gone"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        coVerify(exactly = 1) { service.removeListing(Actor.Staff(STAFF), any(), "aqua-crates", Marketplace.SPIGOTMC) }
    }

    @Test
    fun `archived products are not refused by the routes, the service decides`() = testApplication {
        serve()
        coEvery { service.update(any(), any(), "old", any()) } returns ProductResult.Ok(product)
        coEvery { service.setListing(any(), any(), "old", any()) } returns ProductResult.Ok(product)
        coEvery { service.removeListing(any(), any(), "old", any()) } returns ProductResult.Ok(product)

        val patched = call(HttpMethod.Patch, "$CREATE/old", """{"name":"Old","reason":"rename"}""")
        val listed = call(HttpMethod.Put, "$CREATE/old/listings/spigotmc", """{"url":"https://www.spigotmc.org/resources/1/","amountMinor":500,"currency":"EUR","reason":"list"}""")
        val removed = call(HttpMethod.Delete, "$CREATE/old/listings/spigotmc", """{"reason":"unlist"}""")

        assertEquals(listOf(HttpStatusCode.OK, HttpStatusCode.OK, HttpStatusCode.OK), listOf(patched.status, listed.status, removed.status))
    }

    private companion object {
        const val CREATE = "/api/v1/admin/products"
        const val CREATE_BODY = """{"slug":"aqua","name":"Aqua","reason":"new product"}"""
        const val STAFF = 123456789012345678L
        const val MANAGER_ROLE = 10L
        const val VIEWER_ROLE = 20L
    }
}
