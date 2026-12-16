package gg.aquatic.bot.verify.review

import gg.aquatic.bot.expiry.ExpiryFixture
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@Tag("integration")
class VerificationReviewSchemaIT {
    private val fixture = ExpiryFixture()
    private val product = fixture.product()

    private fun insert(
        user: Long = 1L,
        status: ReviewStatus = ReviewStatus.PENDING,
        payment: String? = null,
        marketplace: String = "BUILTBYBIT",
        size: Int = 100,
    ): Long = runBlocking {
        fixture.database.transaction {
            VerificationReviewTable.insert {
                it[userDiscordId] = user
                it[VerificationReviewTable.marketplace] = marketplace
                it[productId] = product
                it[paymentRef] = payment
                it[proofName] = "proof.png"
                it[proofType] = "image/png"
                it[proofSize] = size
                it[proofUrl] = "https://cdn.discordapp.com/attachments/1/2/proof.png"
                it[VerificationReviewTable.status] = status.name
            }[VerificationReviewTable.id]
        }
    }

    private fun setStatus(id: Long, status: ReviewStatus) = runBlocking {
        fixture.database.transaction {
            VerificationReviewTable.update({ VerificationReviewTable.id eq id }) { it[VerificationReviewTable.status] = status.name }
        }
    }

    @Test
    fun `a member has one pending review per marketplace and product, and a decided one frees the slot`() {
        val first = insert()

        assertFailsWith<SQLException> { insert() }
        insert(user = 2L)
        insert(marketplace = "SPIGOTMC")

        setStatus(first, ReviewStatus.DENIED)
        insert()
        val ofMember = runBlocking {
            fixture.database.transaction {
                VerificationReviewTable.selectAll().where { VerificationReviewTable.userDiscordId eq 1L }.count()
            }
        }
        assertEquals(3L, ofMember)
    }

    @Test
    fun `expiry frees the pending slot without claiming the payment`() {
        val id = insert(payment = "42-7")
        setStatus(id, ReviewStatus.EXPIRED)
        insert(payment = "42-7")
        insert(user = 2L, status = ReviewStatus.APPROVED, payment = "42-7")
    }

    @Test
    fun `a payment is approved for one review only, while pending and denied ones may name it freely`() {
        val first = insert(user = 1L, payment = "42-7")
        insert(user = 2L, payment = "42-7")
        setStatus(first, ReviewStatus.APPROVED)

        val second = insert(user = 3L, payment = "42-7")
        assertFailsWith<SQLException> { setStatus(second, ReviewStatus.APPROVED) }
        insert(user = 4L, status = ReviewStatus.APPROVED, payment = null)
        insert(user = 5L, status = ReviewStatus.APPROVED, payment = null)
    }

    @Test
    fun `the database refuses a hostile payment reference, an unknown marketplace and a proof size out of range`() {
        assertFailsWith<SQLException> { insert(payment = "a b") }
        assertFailsWith<SQLException> { insert(payment = "a;b") }
        assertFailsWith<SQLException> { insert(marketplace = "STEAM") }
        assertFailsWith<SQLException> { insert(size = 0) }
        assertFailsWith<SQLException> { insert(size = 8_388_609) }
        insert(size = 8_388_608)
    }
}
