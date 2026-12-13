package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.write.AdminProductRoutes
import gg.aquatic.bot.api.write.RejectionAudit
import gg.aquatic.bot.api.write.ReplayGuard
import gg.aquatic.bot.api.write.RequestSignature
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.EnvConfig
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The signed API with the staff mapping and service keys only: no `PANEL_*` variable is set. */
@Tag("integration")
class StaffPermissionsIT {
    private val database = PostgresTestDatabase.startedService()
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val secret = "0123456789abcdef0123456789abcdef".toByteArray()

    private val env = mapOf(
        "DISCORD_TOKEN" to "token-sentinel-1",
        "DISCORD_GUILD_ID" to "123456789",
        "DATABASE_URL" to "jdbc:postgresql://db:5432/bot",
        "DATABASE_USER" to "bot",
        "DATABASE_PASSWORD" to "password-sentinel-2",
        "STAFF_ROLE_PERMISSIONS" to "$ROLE:products.manage,licenses.read",
        "BOT_API_KEYS" to "site:MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY",
    )

    @Test
    fun `without the panel a signed product create works and the permissions endpoint lists the keys`() = testApplication {
        val config = EnvConfig.load(env)
        assertNull(config.panel)
        val signature = RequestSignature(checkNotNull(config.api.serviceKeys), clock)
        val replay = ReplayGuard(clock)
        val directory = StaffDirectory { MemberRoles.Member(setOf(ROLE)) }
        val permissions = RolePermissions(checkNotNull(config.staff).rolePermissions)
        val audit = RejectionAudit(RecordingAuditTrail(), clock)
        val products = AdminProductRoutes(
            signature,
            replay,
            directory,
            permissions,
            ProductService(AuditedTransactions(database)),
            audit,
            ApiRateGuard(clock, trustProxy = false, perClient = 30, total = 300),
        )
        val keys = StaffPermissionRoutes(
            signature,
            replay,
            directory,
            permissions,
            audit,
            ApiRateGuard(clock, trustProxy = false, perClient = 30, total = 300),
        )
        application { routing { with(products) { install() }; with(keys) { install() } } }
        val body = """{"slug":"aqua","name":"Aqua","supportedVersions":"1.21","reason":"first release"}"""
        val createPath = "/api/v1/admin/products"
        val permissionsPath = "/api/v1/admin/permissions"

        val created = client.post(createPath) {
            header("X-Bot-Key", "site")
            header("X-Bot-Timestamp", "1700000000")
            header("X-Bot-Actor", STAFF.toString())
            header("X-Bot-Signature", RequestSignature.sign(secret, "1700000000", "POST", createPath, STAFF.toString(), body.toByteArray()))
            setBody(body)
        }
        val read = client.get(permissionsPath) {
            header("X-Bot-Key", "site")
            header("X-Bot-Timestamp", "1700000000")
            header("X-Bot-Actor", STAFF.toString())
            header("X-Bot-Signature", RequestSignature.sign(secret, "1700000000", "GET", permissionsPath, STAFF.toString(), ByteArray(0)))
        }

        assertEquals(HttpStatusCode.OK, created.status)
        assertNotNull(ProductCatalog(database).admin("aqua"))
        assertEquals(HttpStatusCode.OK, read.status)
        assertEquals("""{"userId":"$STAFF","permissions":["products.manage","licenses.read"]}""", read.bodyAsText())
    }

    private companion object {
        const val STAFF = 123456789012345678L
        const val ROLE = 111111111111111111L
    }
}
