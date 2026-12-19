package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.staff.AssetAdminServices
import gg.aquatic.bot.app.ServiceRoutes
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewSearch
import gg.aquatic.bot.config.EnvConfig
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.lookup.MemberSearch
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.ticket.TicketQueue
import io.mockk.mockk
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

/** The signed API with the staff mapping and service keys only. */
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
    fun `a signed product create works and the permissions endpoint lists the keys`() = testApplication {
        val config = EnvConfig.load(env)
        val routes = ServiceRoutes.create(
            checkNotNull(config.api.serviceKeys),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(checkNotNull(config.staff).rolePermissions),
            ProductService(AuditedTransactions(database)),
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
            ProductCatalog(database),
            RejectionAudit(RecordingAuditTrail(), clock),
            RecordingAuditTrail(),
            null,
            AssetAdminServices(mockk(), mockk(), mockk(), mockk(), 1L),
            config.api.trustProxy,
            clock,
        )
        application { routing { routes.forEach { with(it) { install() } } } }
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
