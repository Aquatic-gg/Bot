package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFixture
import gg.aquatic.bot.assets.AssetUploadState
import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.assets.storage.StoredCheck
import gg.aquatic.bot.assets.storage.UploadTarget
import gg.aquatic.bot.assets.unlock.ReviewCheckOutcome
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
import gg.aquatic.bot.staff.audit.StaffAuditAction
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
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** The signed asset routes on a real database: every write is one audit entry on the asset with the staff member and the reason. */
@Tag("integration")
class AssetAdminApiIT {
    private val fixture = AssetFixture()
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private var check = StoredCheck.MISSING
    private val storage = object : AssetStorage {
        override suspend fun uploadTarget(key: String, size: Long, sha256: String, contentType: String, ttl: Duration): UploadTarget? = null
        override suspend fun verify(key: String, size: Long, sha256: String): StoredCheck = check
        override fun downloadUrl(key: String, fileName: String, downloadId: UUID, ttl: Duration): URI? = null
        override suspend fun delete(key: String): Boolean = true
    }

    private fun ApplicationTestBuilder.serve() {
        val routes = AssetAdminRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.ASSETS_READ, Permission.ASSETS_MANAGE))),
            AssetAdminServices(fixture.store, fixture.grants, fixture.checks, storage, 1_000_000L),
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

    @Test
    fun `the last review check shows on the grant and in the review-check search, audited by filter kinds only`() = testApplication {
        serve()
        val product = runBlocking { fixture.product() }
        val checkedAt = Instant.parse("2026-03-04T05:06:07Z")
        runBlocking {
            fixture.checks.record(4242L, product, Marketplace.BUILTBYBIT, ReviewCheckOutcome.NOT_REVIEWED, checkedAt)
            fixture.checks.record(4343L, product, Marketplace.BUILTBYBIT, ReviewCheckOutcome.LOOKUP_UNAVAILABLE, checkedAt)
        }

        val none = json(call(HttpMethod.Post, "$GRANTS/search", """{"userId":"4242"}""").bodyAsText())
        assertEquals(emptyList(), none.getValue("grants").jsonArray.toList())

        val granted = json(call(HttpMethod.Post, GRANTS, """{"reason":"reviewed elsewhere","userId":"4242","product":"crates"}""").bodyAsText())
        val check = granted.getValue("lastReviewCheck").jsonObject
        assertEquals(setOf("marketplace", "outcome", "checkedAt"), check.keys)
        assertEquals("BUILTBYBIT", check.getValue("marketplace").jsonPrimitive.content)
        assertEquals("NOT_REVIEWED", check.getValue("outcome").jsonPrimitive.content)
        assertEquals(checkedAt.toString(), check.getValue("checkedAt").jsonPrimitive.content)
        val listed = json(call(HttpMethod.Post, "$GRANTS/search", """{"userId":"4242","limit":20}""").bodyAsText()).getValue("grants").jsonArray.single().jsonObject
        assertEquals(check, listed.getValue("lastReviewCheck"))

        val byUser = json(call(HttpMethod.Post, CHECKS, """{"userId":"4343"}""").bodyAsText())
        val row = byUser.getValue("checks").jsonArray.single().jsonObject
        assertEquals(setOf("userId", "product", "marketplace", "outcome", "checkedAt"), row.keys)
        assertEquals("LOOKUP_UNAVAILABLE", row.getValue("outcome").jsonPrimitive.content)
        assertEquals("crates", row.getValue("product").jsonPrimitive.content)

        val byProduct = json(call(HttpMethod.Post, CHECKS, """{"product":"crates","limit":1}""").bodyAsText())
        assertEquals(listOf("4343"), byProduct.getValue("checks").jsonArray.map { it.jsonObject.getValue("userId").jsonPrimitive.content })
        val next = byProduct.getValue("nextCursor").jsonPrimitive.content
        val rest = json(call(HttpMethod.Post, CHECKS, """{"product":"crates","limit":1,"cursor":"$next"}""").bodyAsText())
        assertEquals(listOf("4242"), rest.getValue("checks").jsonArray.map { it.jsonObject.getValue("userId").jsonPrimitive.content })

        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Post, CHECKS, """{"product":"nothing"}""").status)
        val audited = trail.events.filter { it.action == StaffAuditAction.ASSET_REVIEW_CHECK_LIST }
        assertEquals(listOf("userId", "product", "product"), audited.map { it.detail })
    }

    @Test
    fun `a complete for an object that is not in the bucket yet is 422 file_missing, stays pending and succeeds after the upload`() = testApplication {
        serve()
        val product = runBlocking { fixture.product() }
        val asset = runBlocking { fixture.asset(product, withFile = false) }
        val upload = runBlocking { checkNotNull(fixture.store.beginUpload(asset.id, "assets/${asset.id}/k", "a.zip", 10, "a".repeat(64), "application/zip", fixture.later())) }
        val path = "$ASSETS/${asset.id}/uploads/${upload.id}/complete"
        check = StoredCheck.MISSING

        val missing = call(HttpMethod.Post, path, """{"reason":"upload finished"}""")

        assertEquals(HttpStatusCode.UnprocessableEntity, missing.status)
        assertEquals("""{"error":"file_missing"}""", missing.bodyAsText())
        assertEquals(AssetUploadState.PENDING, runBlocking { fixture.store.upload(upload.id) }?.state)

        check = StoredCheck.OK
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, path, """{ "reason": "upload finished" }""").status)
        assertEquals(AssetUploadState.DONE, runBlocking { fixture.store.upload(upload.id) }?.state)
    }

    @Test
    fun `a complete for an object that differs is 422 file_mismatch and the upload fails`() = testApplication {
        serve()
        val product = runBlocking { fixture.product() }
        val asset = runBlocking { fixture.asset(product, withFile = false) }
        val upload = runBlocking { checkNotNull(fixture.store.beginUpload(asset.id, "assets/${asset.id}/k", "a.zip", 10, "a".repeat(64), "application/zip", fixture.later())) }
        check = StoredCheck.MISMATCH

        val answer = call(HttpMethod.Post, "$ASSETS/${asset.id}/uploads/${upload.id}/complete", """{"reason":"upload finished"}""")

        assertEquals(HttpStatusCode.UnprocessableEntity, answer.status)
        assertEquals("""{"error":"file_mismatch"}""", answer.bodyAsText())
        assertEquals(AssetUploadState.FAILED, runBlocking { fixture.store.upload(upload.id) }?.state)
    }

    @Test
    fun `the asset search filters by kind and access and every read is one audit row naming the filter kinds`() = testApplication {
        serve()
        val product = runBlocking { fixture.product() }
        val open = runBlocking { fixture.asset(product) }
        val locked = runBlocking { fixture.asset(product, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT) }
        suspend fun ids(body: String): List<String> = json(call(HttpMethod.Post, "$ASSETS/search", body).bodyAsText())
            .getValue("assets").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

        assertEquals(listOf(locked.id.toString()), ids("""{"access":"REVIEW_LOCKED"}"""))
        assertEquals(listOf(locked.id.toString()), ids("""{ "access": "REVIEW_LOCKED" }"""))
        assertEquals(listOf(locked.id.toString(), open.id.toString()), ids("""{"kind":"CONFIG","product":"crates"}"""))
        assertEquals(emptyList(), ids("""{"kind":"MODEL"}"""))
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "$ASSETS/search", """{"kind":"NOPE"}""").status)
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "$ASSETS/search", """{"access":"open"}""").status)

        val audited = trail.events.filter { it.action == StaffAuditAction.ASSET_LIST }
        assertEquals(listOf("access", "access", "product,kind", "kind"), audited.map { it.detail })
    }

    private companion object {
        const val ASSETS = "/api/v1/admin/assets"
        const val GRANTS = "/api/v1/admin/asset-grants"
        const val CHECKS = "/api/v1/admin/asset-review-checks/search"
        const val ROLE = 4001L
    }
}
