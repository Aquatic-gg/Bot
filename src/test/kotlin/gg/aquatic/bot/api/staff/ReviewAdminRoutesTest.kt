package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviews.ModerationMark
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewProduct
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.importing.ImportProblem
import gg.aquatic.bot.reviews.importing.ReviewImportResult
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewModerationResult
import gg.aquatic.bot.reviews.moderation.ReviewSearch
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
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewAdminRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val search = mockk<ReviewSearch>()
    private val moderation = mockk<ReviewModeration>()
    private val importer = mockk<ReviewImporter>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(MODERATOR_ROLE))

    private val posted = Instant.parse("2026-03-01T10:00:00Z")
    private val hidden = Review(
        id = 41,
        origin = ReviewOrigin.MARKETPLACE,
        marketplace = Marketplace.BUILTBYBIT,
        reviewRef = "ref-secret",
        product = ReviewProduct(7, "aqua", "Aqua"),
        rating = 5,
        text = "Great plugin",
        author = "Kara",
        reviewedAt = posted,
        sortAt = posted,
        sourceUrl = null,
        verifiedBuyer = true,
        state = ReviewState.HIDDEN,
        moderation = ModerationMark(posted, STAFF, "spam"),
        delisted = false,
        firstSeenAt = posted,
    )

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.WRITE_PER_CLIENT) {
        coEvery { catalog.admin("aqua") } returns Product(
            7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ARCHIVED,
            OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
        )
        coEvery { catalog.admin("ghost") } returns null
        val routes = ReviewAdminRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(MODERATOR_ROLE to setOf(Permission.REVIEWS_MODERATE), READER_ROLE to setOf(Permission.AUDIT_READ))),
            search,
            moderation,
            importer,
            catalog,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = ApiRateGuard.WRITE_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun nothingReachedAService() {
        coVerify(exactly = 0) { search.search(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { moderation.hide(any(), any(), any()) }
        coVerify(exactly = 0) { moderation.restore(any(), any(), any()) }
        coVerify(exactly = 0) { moderation.delete(any(), any(), any()) }
        coVerify(exactly = 0) { importer.import(any(), any()) }
    }

    private fun csvOf(rows: Int, textLength: Int): String {
        val text = "x".repeat(textLength)
        return "author,product,rating,text,date,source_url\n" + (1..rows).joinToString("\n") { "Kara$it,aqua,5,$text,2026-01-01," }
    }

    @Test
    fun `without reviews-moderate every operation is 403 and audited as denied with the actor`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()
        val reason = """{"reason":"for a test"}"""

        val answers = listOf(
            call(HttpMethod.Post, SEARCH, "{}"),
            call(HttpMethod.Post, "$REVIEWS/41/hide", reason),
            call(HttpMethod.Post, "$REVIEWS/41/restore", reason),
            call(HttpMethod.Delete, "$REVIEWS/41", reason),
            call(HttpMethod.Post, IMPORT, """{"reason":"for a test","csv":"a"}"""),
        )

        assertEquals(List(5) { HttpStatusCode.Forbidden }, answers.map { it.status })
        assertEquals(
            listOf(StaffAuditAction.API_READ_DENIED) + List(4) { StaffAuditAction.API_WRITE_DENIED },
            trail.events.map { it.action },
        )
        assertEquals(setOf(STAFF), trail.events.map { it.actorId }.toSet())
        assertEquals(setOf("missing_permission"), trail.events.map { it.detail }.toSet())
        nothingReachedAService()
    }

    @Test
    fun `a write without a usable reason is 400 naming reason and reaches no service`() = testApplication {
        serve()

        val answers = listOf(
            call(HttpMethod.Post, "$REVIEWS/41/hide", "{}"),
            call(HttpMethod.Post, "$REVIEWS/41/restore", """{"reason":"ab"}"""),
            call(HttpMethod.Delete, "$REVIEWS/41", """{"reason":7}"""),
        )

        for (answer in answers) {
            assertEquals(HttpStatusCode.BadRequest, answer.status)
            assertEquals("""{"error":"invalid_field","field":"reason"}""", answer.bodyAsText())
        }
        val noReason = call(HttpMethod.Post, IMPORT, """{"rows":[{"author":"Kara","text":"hi"}]}""")
        assertEquals(HttpStatusCode.BadRequest, noReason.status)
        assertEquals(
            """{"error":"invalid_rows","problems":[{"row":null,"field":"reason","problem":"must be 3 to ${Reason.MAX_LENGTH} characters of text"}]}""",
            noReason.bodyAsText(),
        )
        nothingReachedAService()
    }

    @Test
    fun `a search with a reason, an unknown field or a bad filter is 400 and is not served`() = testApplication {
        serve()
        val cases = listOf(
            """{"reason":"for a test"}""" to "reason",
            """{"limit":0}""" to "limit",
            """{"limit":51}""" to "limit",
            """{"rating":6}""" to "rating",
            """{"state":"visible"}""" to "state",
            """{"origin":"SOMEWHERE"}""" to "origin",
            """{"cursor":"garbage!"}""" to "cursor",
            """{"product":"NOT A SLUG"}""" to "product",
            """{"buyer":"1"}""" to "buyer",
        )

        for ((body, field) in cases) {
            val answer = call(HttpMethod.Post, SEARCH, body)
            assertEquals(HttpStatusCode.BadRequest, answer.status, body)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", answer.bodyAsText(), body)
        }
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Post, SEARCH, """{"product":"ghost"}""").status)
        nothingReachedAService()
    }

    @Test
    fun `a search passes its filters on and answers staff fields without any marketplace reference`() = testApplication {
        serve()
        coEvery { search.search(any(), any(), any(), any(), any(), any()) } returns ReviewPage(listOf(hidden), null)

        val answer = call(HttpMethod.Post, SEARCH, """{"product":"aqua","rating":5,"state":"HIDDEN","origin":"MARKETPLACE","limit":5}""")

        assertEquals(HttpStatusCode.OK, answer.status)
        val body = answer.bodyAsText()
        assertEquals(false, body.contains("ref-secret"))
        assertEquals(true, body.contains(""""state":"HIDDEN""""))
        assertEquals(true, body.contains(""""moderation":{"at":"2026-03-01T10:00:00Z","userId":"$STAFF","reason":"spam"}"""))
        coVerify {
            search.search(
                match { it.discordUserId == STAFF },
                setOf(MODERATOR_ROLE),
                match { it.productId == 7L && it.rating == 5 && it.state == ReviewState.HIDDEN && it.origin == ReviewOrigin.MARKETPLACE },
                5,
                null,
                "/api/v1/admin/reviews/search",
            )
        }
    }

    @Test
    fun `hide, restore and delete answer by what the moderation did`() = testApplication {
        serve()
        val reason = """{"reason":"for a test"}"""
        coEvery { moderation.hide(any(), any(), 41) } returns ReviewModerationResult.Changed(hidden)
        coEvery { moderation.hide(any(), any(), 42) } returns ReviewModerationResult.Unchanged(hidden)
        coEvery { moderation.hide(any(), any(), 43) } returns ReviewModerationResult.AlreadyDeleted
        coEvery { moderation.restore(any(), any(), 44) } returns ReviewModerationResult.NotFound
        coEvery { moderation.delete(any(), any(), 45) } returns ReviewModerationResult.StillVisible
        coEvery { moderation.delete(any(), any(), 46) } returns ReviewModerationResult.Changed(hidden)
        coEvery { moderation.delete(any(), any(), 47) } returns ReviewModerationResult.AlreadyDeleted

        val answers = listOf(
            call(HttpMethod.Post, "$REVIEWS/41/hide", reason),
            call(HttpMethod.Post, "$REVIEWS/42/hide", reason),
            call(HttpMethod.Post, "$REVIEWS/43/hide", reason),
            call(HttpMethod.Post, "$REVIEWS/44/restore", reason),
            call(HttpMethod.Delete, "$REVIEWS/45", reason),
            call(HttpMethod.Delete, "$REVIEWS/46", reason),
            call(HttpMethod.Delete, "$REVIEWS/47", reason),
        )

        assertEquals(
            listOf(
                HttpStatusCode.OK, HttpStatusCode.OK, HttpStatusCode.Conflict, HttpStatusCode.NotFound,
                HttpStatusCode.Conflict, HttpStatusCode.OK, HttpStatusCode.OK,
            ),
            answers.map { it.status },
        )
        assertEquals("""{"error":"review_deleted"}""", answers[2].bodyAsText())
        assertEquals("""{"error":"review_visible"}""", answers[4].bodyAsText())
        assertEquals("""{"id":46,"state":"DELETED","alreadyDeleted":false}""", answers[5].bodyAsText())
        assertEquals("""{"id":47,"state":"DELETED","alreadyDeleted":true}""", answers[6].bodyAsText())
    }

    @Test
    fun `a review id that is not a positive number is 400 and reaches no service`() = testApplication {
        serve()

        val answers = listOf("abc", "0", "-1", "12345678901234567890").map {
            call(HttpMethod.Post, "$REVIEWS/$it/hide", """{"reason":"for a test"}""")
        }

        assertEquals(List(4) { """{"error":"invalid_field","field":"reviewId"}""" }, answers.map { it.bodyAsText() })
        nothingReachedAService()
    }

    @Test
    fun `an import of 300 KiB is accepted while a product-sized write over 16 KiB is 413`() = testApplication {
        serve()
        coEvery { importer.import(any(), any()) } returns
            ReviewImportResult.Imported(listOf(ReviewImportResult.Row(1, ReviewImportResult.Status.CREATED, 9)))
        val body = """{"reason":"for a test","csv":${JsonPrimitive(csvOf(rows = 100, textLength = 3000))}}"""
        assertEquals(true, body.length in 300_000..400_000)

        val imported = call(HttpMethod.Post, IMPORT, body)
        val tooLarge = call(HttpMethod.Post, "$REVIEWS/41/hide", """{"reason":"${"x".repeat(16 * 1024)}"}""")

        assertEquals(HttpStatusCode.OK, imported.status)
        assertEquals("""{"rows":[{"row":1,"status":"created","id":9}]}""", imported.bodyAsText())
        assertEquals(HttpStatusCode.PayloadTooLarge, tooLarge.status)
        assertEquals("payload_too_large", trail.events.single().detail)
        coVerify(exactly = 1) { importer.import(any(), any()) }
        coVerify(exactly = 0) { moderation.hide(any(), any(), any()) }
    }

    @Test
    fun `an import over 512 KiB is 413`() = testApplication {
        serve()
        val body = """{"reason":"for a test","csv":"${"x".repeat(512 * 1024)}"}"""

        val answer = call(HttpMethod.Post, IMPORT, body)

        assertEquals(HttpStatusCode.PayloadTooLarge, answer.status)
        nothingReachedAService()
    }

    @Test
    fun `rows the importer finds invalid are 400 invalid_rows with row, field and problem`() = testApplication {
        serve()
        coEvery { importer.import(any(), any()) } returns
            ReviewImportResult.InvalidRows(listOf(ImportProblem(3, "rating", "must be 1 to 5"), ImportProblem(null, "csv", "bad")))

        val answer = call(HttpMethod.Post, IMPORT, """{"reason":"for a test","rows":[{"author":"Kara","text":"hi"}]}""")

        assertEquals(HttpStatusCode.BadRequest, answer.status)
        assertEquals(
            """{"error":"invalid_rows","problems":[{"row":3,"field":"rating","problem":"must be 1 to 5"},{"row":null,"field":"csv","problem":"bad"}]}""",
            answer.bodyAsText(),
        )
    }

    private companion object {
        const val REVIEWS = "/api/v1/admin/reviews"
        const val SEARCH = "$REVIEWS/search"
        const val IMPORT = "$REVIEWS/import"
        const val MODERATOR_ROLE = 900L
        const val READER_ROLE = 901L
    }
}
