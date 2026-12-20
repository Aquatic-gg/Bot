package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.assets.Asset
import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFilter
import gg.aquatic.bot.assets.AssetKind
import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.assets.grant.AssetGrants
import gg.aquatic.bot.assets.storage.UnconfiguredAssetStorage
import gg.aquatic.bot.assets.unlock.ReviewCheckStore
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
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
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class AssetAdminRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val store = mockk<AssetStore>()
    private val grants = mockk<AssetGrants>()
    private val checks = mockk<ReviewCheckStore>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(MANAGER_ROLE))

    private val created = Instant.parse("2026-03-01T10:00:00Z")
    private val existing = Asset(5, 7, "Pack", "", "1.0", AssetKind.CONFIG, AssetAccess.OPEN, null, null, 0, null, created, created)

    private fun ApplicationTestBuilder.serve() {
        coEvery { catalog.admin("aqua") } returns Product(
            7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
            OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
        )
        coEvery { store.get(5) } returns existing
        coEvery { catalog.adminList() } returns emptyList()
        val routes = AssetAdminRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(MANAGER_ROLE to setOf(Permission.ASSETS_MANAGE), READER_ROLE to setOf(Permission.ASSETS_READ))),
            AssetAdminServices(store, grants, checks, UnconfiguredAssetStorage, 1_000_000L),
            catalog,
            trail,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.WRITE_PER_CLIENT, total = ApiRateGuard.WRITE_TOTAL),
            clock,
        )
        application { routing { with(routes) { install() } } }
    }

    private fun nothingWasWritten() {
        coVerify(exactly = 0) { store.create(any(), any(), any()) }
        coVerify(exactly = 0) { store.update(any(), any(), any(), any()) }
        coVerify(exactly = 0) { store.archive(any(), any(), any()) }
        coVerify(exactly = 0) { store.restore(any(), any(), any()) }
        coVerify(exactly = 0) { store.beginUpload(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { grants.grantStaff(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { grants.revoke(any(), any(), any()) }
    }

    @Test
    fun `a caller holding only assets-read cannot create and is audited as denied`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()

        val answer = call(HttpMethod.Post, ASSETS, """{"reason":"for a test","product":"aqua","title":"Pack","kind":"CONFIG","access":"OPEN"}""")

        assertEquals(HttpStatusCode.Forbidden, answer.status)
        assertEquals(listOf(StaffAuditAction.API_WRITE_DENIED), trail.events.map { it.action })
        assertEquals(listOf("missing_permission"), trail.events.map { it.detail })
        nothingWasWritten()
    }

    @Test
    fun `without any asset permission every operation is 403`() = testApplication {
        roles = MemberRoles.Member(setOf(NOBODY_ROLE))
        serve()
        val reason = """{"reason":"for a test"}"""

        val answers = listOf(
            call(HttpMethod.Post, "$ASSETS/search", "{}"),
            call(HttpMethod.Post, "$GRANTS/search", "{}"),
            call(HttpMethod.Post, CHECKS, "{}"),
            call(HttpMethod.Post, "$ASSETS/5/archive", reason),
            call(HttpMethod.Post, "$ASSETS/5/restore", reason),
            call(HttpMethod.Post, "$GRANTS/9/revoke", reason),
        )

        assertEquals(List(6) { HttpStatusCode.Forbidden }, answers.map { it.status })
        coVerify(exactly = 0) { checks.search(any()) }
        nothingWasWritten()
    }

    @Test
    fun `a caller holding only assets-read cannot restore and is audited as denied`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()

        val answer = call(HttpMethod.Post, "$ASSETS/5/restore", """{"reason":"for a test"}""")

        assertEquals(HttpStatusCode.Forbidden, answer.status)
        assertEquals(listOf(StaffAuditAction.API_WRITE_DENIED), trail.events.map { it.action })
        assertEquals(listOf("missing_permission"), trail.events.map { it.detail })
        nothingWasWritten()
    }

    @Test
    fun `a restore without a usable reason is 400 naming reason`() = testApplication {
        serve()

        val answers = listOf(
            call(HttpMethod.Post, "$ASSETS/5/restore", "{}"),
            call(HttpMethod.Post, "$ASSETS/5/restore", """{"reason":"ab"}"""),
        )

        for (answer in answers) {
            assertEquals(HttpStatusCode.BadRequest, answer.status)
            assertEquals("""{"error":"invalid_field","field":"reason"}""", answer.bodyAsText())
        }
        nothingWasWritten()
    }

    @Test
    fun `a review-locked asset without a marketplace is 400 naming unlockMarketplace`() = testApplication {
        serve()

        val answer = call(HttpMethod.Post, ASSETS, """{"reason":"for a test","product":"aqua","title":"Pack","kind":"CONFIG","access":"REVIEW_LOCKED"}""")

        assertEquals(HttpStatusCode.BadRequest, answer.status)
        assertEquals("""{"error":"invalid_field","field":"unlockMarketplace"}""", answer.bodyAsText())
        nothingWasWritten()
    }

    @Test
    fun `a grant without a usable reason is 400 naming reason`() = testApplication {
        serve()

        val answers = listOf(
            call(HttpMethod.Post, GRANTS, """{"userId":"1234","product":"aqua"}"""),
            call(HttpMethod.Post, GRANTS, """{"reason":"ab","userId":"1234","product":"aqua"}"""),
        )

        for (answer in answers) {
            assertEquals(HttpStatusCode.BadRequest, answer.status)
            assertEquals("""{"error":"invalid_field","field":"reason"}""", answer.bodyAsText())
        }
        nothingWasWritten()
    }

    @Test
    fun `a search limit of 51 is 400 and audited as a denied read`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()

        val answers = listOf(
            call(HttpMethod.Post, "$ASSETS/search", """{"limit":51}"""),
            call(HttpMethod.Post, "$GRANTS/search", """{"limit":51}"""),
            call(HttpMethod.Post, CHECKS, """{"limit":51}"""),
        )

        for (answer in answers) {
            assertEquals(HttpStatusCode.BadRequest, answer.status)
            assertEquals("""{"error":"invalid_field","field":"limit"}""", answer.bodyAsText())
        }
        assertEquals(List(3) { StaffAuditAction.API_READ_DENIED }, trail.events.map { it.action })
        assertEquals(List(3) { "limit_exceeded" }, trail.events.map { it.detail })
        coVerify(exactly = 0) { store.staffList(any()) }
        coVerify(exactly = 0) { grants.search(any()) }
        coVerify(exactly = 0) { checks.search(any()) }
    }

    @Test
    fun `a search passes kind and access to the store and names them in the audit detail`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        val filter = slot<AssetFilter>()
        coEvery { store.staffList(capture(filter)) } returns emptyList()
        serve()

        val answer = call(HttpMethod.Post, "$ASSETS/search", """{"kind":"MODEL","access":"REVIEW_LOCKED"}""")

        assertEquals(HttpStatusCode.OK, answer.status)
        assertEquals(AssetKind.MODEL, filter.captured.kind)
        assertEquals(AssetAccess.REVIEW_LOCKED, filter.captured.access)
        assertEquals(listOf("kind,access"), trail.events.map { it.detail })
    }

    @Test
    fun `an unknown kind or access in a search is 400 naming the field and reads nothing`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()

        val answers = listOf(
            call(HttpMethod.Post, "$ASSETS/search", """{"kind":"config"}""") to "kind",
            call(HttpMethod.Post, "$ASSETS/search", """{"access":"LOCKED"}""") to "access",
        )

        for ((answer, field) in answers) {
            assertEquals(HttpStatusCode.BadRequest, answer.status)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", answer.bodyAsText())
        }
        coVerify(exactly = 0) { store.staffList(any()) }
    }

    @Test
    fun `two identical searches write two list rows each naming the filter kinds`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        coEvery { store.staffList(any()) } returns emptyList()
        serve()

        // the fixed timestamp makes byte-identical bodies a replay, so the same search is spelled twice
        call(HttpMethod.Post, "$ASSETS/search", """{"kind":"CONFIG"}""")
        call(HttpMethod.Post, "$ASSETS/search", """{ "kind": "CONFIG" }""")

        assertEquals(List(2) { StaffAuditAction.ASSET_LIST }, trail.events.map { it.action })
        assertEquals(List(2) { "kind" }, trail.events.map { it.detail })
    }

    @Test
    fun `an upload without a configured object store is 503 and nothing is recorded`() = testApplication {
        serve()

        val answer = call(HttpMethod.Post, "$ASSETS/5/upload", """{"fileName":"pack.zip","size":10,"sha256":"${"a".repeat(64)}"}""")

        assertEquals(HttpStatusCode.ServiceUnavailable, answer.status)
        assertEquals("""{"error":"unavailable"}""", answer.bodyAsText())
        nothingWasWritten()
    }

    @Test
    fun `an upload with a bad size, hash or unknown field is 400 before the asset is read`() = testApplication {
        serve()
        val hash = "a".repeat(64)

        val answers = listOf(
            call(HttpMethod.Post, "$ASSETS/5/upload", """{"fileName":"pack.zip","size":0,"sha256":"$hash"}""") to "size",
            call(HttpMethod.Post, "$ASSETS/5/upload", """{"fileName":"pack.zip","size":1000001,"sha256":"$hash"}""") to "size",
            call(HttpMethod.Post, "$ASSETS/5/upload", """{"fileName":"pack.zip","size":10,"sha256":"xyz"}""") to "sha256",
            call(HttpMethod.Post, "$ASSETS/5/upload", """{"fileName":"..","size":10,"sha256":"$hash"}""") to "fileName",
        )

        for ((answer, field) in answers) {
            assertEquals(HttpStatusCode.BadRequest, answer.status)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", answer.bodyAsText())
        }
        nothingWasWritten()
    }

    private companion object {
        const val ASSETS = "/api/v1/admin/assets"
        const val CHECKS = "/api/v1/admin/asset-review-checks/search"
        const val GRANTS = "/api/v1/admin/asset-grants"
        const val MANAGER_ROLE = 3001L
        const val READER_ROLE = 3002L
        const val NOBODY_ROLE = 3003L
    }
}
