package gg.aquatic.bot.verify.review

import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object VerificationReviewTable : Table("verification_reviews") {
    val id = long("id").autoIncrement()
    val userDiscordId = long("user_discord_id")
    val marketplace = varchar("marketplace", 16)
    val productId = long("product_id").references(ProductTable.id)
    val paymentRef = varchar("payment_ref", 64).nullable()
    val note = varchar("note", 300).nullable()
    val proofName = varchar("proof_name", 100)
    val proofType = varchar("proof_type", 40)
    val proofSize = integer("proof_size")
    val proofUrl = varchar("proof_url", 512)
    val status = varchar("status", 16)
    val messageId = long("message_id").nullable()
    val decidedBy = long("decided_by").nullable()
    val decidedAt = timestampWithTimeZone("decided_at").nullable()
    val reminderAttemptedAt = timestampWithTimeZone("reminder_attempted_at").nullable()
    val licenseId = long("license_id").references(LicenseTable.id).nullable()
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        index(
            "verification_reviews_pending",
            true,
            userDiscordId,
            marketplace,
            productId,
            filterCondition = { status eq ReviewStatus.PENDING.name },
        )
        index(
            "verification_reviews_approved_payment",
            true,
            marketplace,
            paymentRef,
            filterCondition = { (status eq ReviewStatus.APPROVED.name) and paymentRef.isNotNull() },
        )
        index("verification_reviews_user_pending", false, userDiscordId, filterCondition = { status eq ReviewStatus.PENDING.name })
        index("verification_reviews_pending_age", false, createdAt, id, filterCondition = { status eq ReviewStatus.PENDING.name })
    }
}
