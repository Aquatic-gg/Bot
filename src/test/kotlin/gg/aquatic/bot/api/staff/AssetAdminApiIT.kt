package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFixture
import gg.aquatic.bot.assets.storage.UnconfiguredAssetStorage
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** The signed asset routes on a real database: every write is one audit entry on the asset with the staff member and the reason. */
@Tag("integration")
class AssetAdminApiIT {
    private val fixture = AssetFixture()
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()

    private fun ApplicationTestBuilder.serve() {
        val routes = AssetAdminRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.ASSETS_READ, Permission.ASSETS_MANAGE))),
            AssetAdminServices(fixture.store, fixture.grants, UnconfiguredAssetStorage, 1_000_000L),
            ProductCatalog(fixture.database),
            trail,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.WRITE_PER_CLIENT, total = ApiRateGuard.WRITE_TOTAL),
            clock,
        )
        application { routing { with(routes) { install() } } }
    }

    private fun history(assetId: Long): List<AuditEntry> = runBlocking { fixture.log.history(AuditTarget(AuditTargetKind.ASSET, assetId)) }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun assertWritten(entry: AuditEntry, reason: String) {
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals(reason, entry.reason)
        assertEquals(AuditTargetKind.ASSET, entry.target.kind)
    }

    @Test
    fun `create, update and archive each write one audit entry on the asset with the staff member and the reason`() = testApplication {
        serve()
        runBlocking { fixture.product() }

        val created = call(HttpMethod.Post, ASSETS, """{"reason":"new starter pack","product":"crates","title":"Starter","kind":"CONFIG","access":"OPEN"}""")
        assertEquals(HttpStatusCode.OK, created.status)
        assertEquals("no-store", created.headers["Cache-Control"])
        val id = json(created.bodyAsText()).getValue("id").jsonPrimitive.content.toLong()
        assertEquals(1, history(id).size)
        assertWritten(history(id).single(), "new starter pack")

        val updated = call(HttpMethod.Post, "$ASSETS/$id", """{"reason":"fix the title","title":"Starter v2"}""")
        assertEquals(HttpStatusCode.OK, updated.status)
        assertEquals("Starter v2", json(updated.bodyAsText()).getValue("title").jsonPrimitive.content)
        assertEquals(2, history(id).size)
        assertWritten(history(id).last(), "fix the title")

        val same = call(HttpMethod.Post, "$ASSETS/$id", """{"reason":"again","title":"Starter v2"}""")
        assertEquals(HttpStatusCode.Conflict, same.status)
        assertEquals(2, history(id).size)

        val archived = call(HttpMethod.Post, "$ASSETS/$id/archive", """{"reason":"outdated pack"}""")
        assertEquals(HttpStatusCode.OK, archived.status)
        assertEquals(true, json(archived.bodyAsText()).getValue("archived").jsonPrimitive.boolean)
        assertEquals(3, history(id).size)
        assertWritten(history(id).last(), "outdated pack")

        val again = call(HttpMethod.Post, "$ASSETS/$id/archive", """{"reason":"outdated pack twice"}""")
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals(3, history(id).size)

        val restored = call(HttpMethod.Post, "$ASSETS/$id/restore", """{"reason":"pack is current again"}""")
        assertEquals(HttpStatusCode.OK, restored.status)
        assertEquals(false, json(restored.bodyAsText()).getValue("archived").jsonPrimitive.boolean)
        assertEquals(4, history(id).size)
        assertWritten(history(id).last(), "pack is current again")
        assertEquals("asset.restore", history(id).last().action.value)

        val live = call(HttpMethod.Post, "$ASSETS/$id/restore", """{"reason":"restored twice"}""")
        assertEquals(HttpStatusCode.Conflict, live.status)
        assertEquals(4, history(id).size)
    }

    @Test
    fun `a grant and its revoke each write one audit entry with the reason and the lists show them`() = testApplication {
        serve()
        val product = runBlocking { fixture.product() }
        val asset = runBlocking { fixture.asset(product, access = AssetAccess.REVIEW_LOCKED, marketplace = Marketplace.BUILTBYBIT) }
        val before = history(asset.id).size

        val granted = call(HttpMethod.Post, GRANTS, """{"reason":"reviewed on Polymart","userId":"4242","product":"crates","asset":"${asset.id}"}""")
        assertEquals(HttpStatusCode.OK, granted.status)
        val grantId = json(granted.bodyAsText()).getValue("id").jsonPrimitive.content
        assertEquals(before + 1, history(asset.id).size)
        assertWritten(history(asset.id).last(), "reviewed on Polymart")

        val duplicate = call(HttpMethod.Post, GRANTS, """{"reason":"reviewed on Polymart again","userId":"4242","product":"crates","asset":"${asset.id}"}""")
        assertEquals(HttpStatusCode.Conflict, duplicate.status)
        assertEquals(before + 1, history(asset.id).size)

        val listed = json(call(HttpMethod.Post, "$GRANTS/search", """{"userId":"4242"}""").bodyAsText())
        assertEquals(listOf(grantId), listed.getValue("grants").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertEquals(1L, json(call(HttpMethod.Post, "$ASSETS/search", """{"product":"crates"}""").bodyAsText()).getValue("assets").jsonArray.first().jsonObject.getValue("activeGrants").jsonPrimitive.content.toLong())

        val revoked = call(HttpMethod.Post, "$GRANTS/$grantId/revoke", """{"reason":"granted by mistake"}""")
        assertEquals(HttpStatusCode.OK, revoked.status)
        assertEquals(before + 2, history(asset.id).size)
        assertWritten(history(asset.id).last(), "granted by mistake")

        val again = call(HttpMethod.Post, "$GRANTS/$grantId/revoke", """{"reason":"granted by mistake twice"}""")
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals(before + 2, history(asset.id).size)
        assertEquals(emptyList(), json(call(HttpMethod.Post, "$GRANTS/search", """{"userId":"4242","limit":20}""").bodyAsText()).getValue("grants").jsonArray.toList())
    }

    private companion object {
        const val ASSETS = "/api/v1/admin/assets"
        const val GRANTS = "/api/v1/admin/asset-grants"
        const val ROLE = 4001L
    }
}
