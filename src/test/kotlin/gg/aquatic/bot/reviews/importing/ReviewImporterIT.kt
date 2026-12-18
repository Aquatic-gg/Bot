package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewRecord
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.store.DatabaseReviewStore
import gg.aquatic.bot.reviews.store.ReviewCursor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class ReviewImporterIT {
    private val database = PostgresTestDatabase.startedService()
    private val store = DatabaseReviewStore(database)
    private val audited = AuditedTransactions(database)
    private val importer = ReviewImporter(audited, store, ProductCatalog(database))
    private val log = AuditLog(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun product(slug: String): ListingRef = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates $slug", null, 7L, null, null)).value
        val result = ProductService(audited).create(staff, reason, input)
        ListingRef(assertIs<ProductResult.Ok<Product>>(result).value.id, "42")
    }

    private fun row(author: String, text: String, vararg extra: Pair<String, String>) =
        JsonObject(mapOf("author" to JsonPrimitive(author), "text" to JsonPrimitive(text)) + extra.associate { it.first to JsonPrimitive(it.second) })

    private fun batch(vararg rows: JsonObject): ImportBatch =
        assertIs<ImportBatch.Parse.Ok>(ImportBatch.parse(JsonObject(mapOf("reason" to JsonPrimitive("because tests"), "rows" to JsonArray(rows.toList()))))).batch

    private suspend fun run(batch: ImportBatch) = assertIs<ReviewImportResult.Imported>(importer.import(staff, batch)).rows

    private suspend fun entries(id: Long) = log.history(AuditTarget(AuditTargetKind.REVIEW, id))

    private suspend fun stored(product: ListingRef): List<Review> = store.adminPage(ReviewFilter(productId = product.productId), 50, null).reviews

    @Test
    fun `one invalid row refuses the whole upload and writes nothing`() = runBlocking {
        val product = product("imp-invalid")
        val slug = "imp-invalid"

        val result = importer.import(
            staff,
            batch(
                row("A", "One", "product" to slug),
                row("B", "Two", "product" to slug),
                row("C", "Three", "product" to slug, "rating" to "9"),
            ),
        )

        assertEquals(listOf(3), assertIs<ReviewImportResult.InvalidRows>(result).problems.map { it.row })
        assertEquals(emptyList(), stored(product))
    }

    @Test
    fun `the same upload as JSON, again, and as CSV creates nothing new`() = runBlocking {
        val product = product("imp-twice")
        val slug = "imp-twice"
        val rows = arrayOf(row("Jane", "Great", "product" to slug, "rating" to "5"), row("Bob", "Fine", "product" to slug))

        val first = run(batch(*rows))
        val second = run(batch(*rows))
        val csv = ImportBatch.parse(
            JsonObject(
                mapOf(
                    "reason" to JsonPrimitive("because tests"),
                    "csv" to JsonPrimitive("author,text,product,rating\r\nJane,Great,$slug,5\r\nBob,Fine,$slug,\r\n"),
                ),
            ),
        )
        val third = run(assertIs<ImportBatch.Parse.Ok>(csv).batch)

        assertEquals(List(2) { ReviewImportResult.Status.CREATED }, first.map { it.status })
        assertEquals(List(2) { ReviewImportResult.Status.EXISTING }, second.map { it.status })
        assertEquals(second, third)
        assertEquals(first.map { it.reviewId }, second.map { it.reviewId })
        assertEquals(2, stored(product).size)
        first.forEach { assertEquals("review.import", entries(it.reviewId).single().action.value) }
    }

    @Test
    fun `an imported review is never a verified buyer, even next to one that is`() = runBlocking {
        val product = product("imp-verified")
        store.record(Marketplace.BUILTBYBIT, product, listOf(ReviewRecord("1", 5, "Real", Instant.parse("2026-05-01T00:00:00Z"), true, null)))

        run(batch(row("Jane", "Imported", "product" to "imp-verified")))

        val reviews = stored(product)
        assertEquals(setOf(ReviewOrigin.MARKETPLACE to true, ReviewOrigin.IMPORTED to false), reviews.map { it.origin to it.verifiedBuyer }.toSet())
    }

    @Test
    fun `uploading a deleted review again reports it deleted and stores nothing`() = runBlocking {
        val product = product("imp-deleted")
        val upload = batch(row("Jane", "Gone soon", "product" to "imp-deleted"))
        val id = run(upload).single().reviewId
        ReviewModeration(audited, store).delete(staff, reason, id)

        val again = run(upload).single()

        assertEquals(ReviewImportResult.Status.DELETED, again.status)
        assertEquals(id, again.reviewId)
        val review = stored(product).single()
        assertEquals(ReviewState.DELETED, review.state)
        assertEquals(null, review.text)
        assertEquals(1, entries(id).count { it.action.value == "review.import" })
    }

    @Test
    fun `twelve legacy rows with only an author and a text list after the dated ones`() = runBlocking {
        val product = product("imp-legacy")
        val legacy = (1..12).map { row("Legacy $it", "Praise number $it") }
        val dated = row("Dated", "Has a day", "date" to "2026-03-01", "product" to "imp-legacy")

        val created = run(batch(*(legacy + dated).toTypedArray()))

        assertTrue(created.all { it.status == ReviewImportResult.Status.CREATED })
        val seen = mutableListOf<Review>()
        var cursor: ReviewCursor? = null
        do {
            val page = store.publicPage(null, 50, cursor)
            seen += page.reviews
            cursor = page.next
        } while (cursor != null)
        val ours = seen.filter { it.author == "Dated" || it.author?.startsWith("Legacy ") == true }
        assertEquals("Dated", ours.first().author)
        assertEquals(13, ours.size)
        assertTrue(ours.drop(1).all { it.reviewedAt == null && it.rating == null && it.product == null && !it.verifiedBuyer })
        assertFalse(ours.any { it.sourceUrl != null })
        assertEquals(1, stored(product).size)
    }
}
