package gg.aquatic.bot.assets

import gg.aquatic.bot.punishment.PunishmentTable
import gg.aquatic.bot.punishment.PunishmentType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Instant
import java.time.ZoneOffset

/**
 * The active license suspensions and blacklists of one member. A ban does not end a license, so assets must be hidden by
 * it separately: a punishment without a product blocks every product, one with a product only that product.
 */
class AssetAccessBlocks private constructor(private val everything: Boolean, private val products: Set<Long>) {
    fun blocks(productId: Long): Boolean = everything || productId in products

    companion object {
        private val WITHHOLDING = PunishmentType.entries.filter { it.withholdsAccess }.map { it.name }

        fun read(tx: JdbcTransaction, memberDiscordId: Long, now: Instant): AssetAccessBlocks = tx.run {
            val rows = PunishmentTable.selectAll()
                .where {
                    (PunishmentTable.userDiscordId eq memberDiscordId) and (PunishmentTable.type inList WITHHOLDING) and
                        PunishmentTable.endedAt.isNull() and
                        (PunishmentTable.expiresAt.isNull() or (PunishmentTable.expiresAt greater now.atOffset(ZoneOffset.UTC)))
                }
                .map { it[PunishmentTable.productId] }
            AssetAccessBlocks(rows.any { it == null }, rows.filterNotNull().toSet())
        }
    }
}
