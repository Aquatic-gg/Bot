package gg.aquatic.bot.api.write

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

@Tag("integration")
class AdminProductWriteIT {
    private val database = PostgresTestDatabase.startedService()
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val secret = "0123456789abcdef0123456789abcdef".toByteArray()

    @Test
    fun `a signed create stores the product and audits it with the staff member named in X-Bot-Actor`() = testApplication {
        val routes = AdminProductRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to secret)), clock),
            ReplayGuard(clock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.PRODUCTS_MANAGE))),
            ProductService(AuditedTransactions(database)),
            RejectionAudit(RecordingAuditTrail(), clock),
            ApiRateGuard(clock, trustProxy = false, perClient = 30, total = 300),
        )
        application { routing { with(routes) { install() } } }
        val body = """{"slug":"aqua","name":"Aqua","supportedVersions":"1.21","reason":"first release"}"""
        val path = "/api/v1/admin/products"

        val response = client.post(path) {
            header("X-Bot-Key", "site")
            header("X-Bot-Timestamp", "1700000000")
            header("X-Bot-Actor", STAFF.toString())
            header("X-Bot-Signature", RequestSignature.sign(secret, "1700000000", "POST", path, STAFF.toString(), body.toByteArray()))
            setBody(body)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val stored = assertNotNull(ProductCatalog(database).admin("aqua"))
        assertEquals("1.21", stored.supportedVersions)
        val entry = AuditLog(database).history(AuditTarget(AuditTargetKind.PRODUCT, stored.id)).single()
        assertEquals(AuditAction("product.create"), entry.action)
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals("first release", entry.reason)
    }

    @Test
    fun `an archived product can still be patched, listed and unlisted over the API`() = testApplication {
        val service = ProductService(AuditedTransactions(database))
        val routes = AdminProductRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to secret)), clock),
            ReplayGuard(clock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.PRODUCTS_MANAGE))),
            service,
            RejectionAudit(RecordingAuditTrail(), clock),
            ApiRateGuard(clock, trustProxy = false, perClient = 30, total = 300),
        )
        application { routing { with(routes) { install() } } }
        val reason = checkNotNull(Reason.parse("setup of the test"))
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input("old", "Old", null, null, null, null)).value
        check(service.create(Actor.Staff(STAFF), reason, input) is ProductResult.Ok)
        check(service.archive(Actor.Staff(STAFF), reason, "old") is ProductResult.Ok)
        val listing = """{"url":"https://www.spigotmc.org/resources/1/","amountMinor":500,"currency":"EUR","reason":"list"}"""

        val patched = signed(HttpMethod.Patch, "/api/v1/admin/products/old", """{"name":"Older","reason":"rename"}""")
        val listed = signed(HttpMethod.Put, "/api/v1/admin/products/old/listings/spigotmc", listing)
        val removed = signed(HttpMethod.Delete, "/api/v1/admin/products/old/listings/spigotmc", """{"reason":"unlist"}""")

        assertEquals(listOf(HttpStatusCode.OK, HttpStatusCode.OK, HttpStatusCode.OK), listOf(patched, listed, removed))
    }

    private suspend fun ApplicationTestBuilder.signed(method: HttpMethod, path: String, body: String): HttpStatusCode =
        client.request(path) {
            this.method = method
            header("X-Bot-Key", "site")
            header("X-Bot-Timestamp", "1700000000")
            header("X-Bot-Actor", STAFF.toString())
            header("X-Bot-Signature", RequestSignature.sign(secret, "1700000000", method.value, path, STAFF.toString(), body.toByteArray()))
            setBody(body)
        }.status

    private companion object {
        const val STAFF = 123456789012345678L
        const val ROLE = 10L
    }
}
