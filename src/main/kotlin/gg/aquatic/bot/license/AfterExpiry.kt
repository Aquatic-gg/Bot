package gg.aquatic.bot.license

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import java.time.OffsetDateTime

/**
 * `(expires_at, id) > (expiresAt, id)` as one row-value comparison, so Postgres reads it as an index range over
 * `licenses_expiry_order` instead of filtering an OR of two terms.
 */
internal class AfterExpiry(private val expiresAt: OffsetDateTime, private val id: Long) : Op<Boolean>() {
    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder {
            append("(")
            append(LicenseTable.expiresAt)
            append(", ")
            append(LicenseTable.id)
            append(") > (")
            registerArgument(LicenseTable.expiresAt, expiresAt)
            append(", ")
            registerArgument(LicenseTable.id, id)
            append(")")
        }
    }
}
