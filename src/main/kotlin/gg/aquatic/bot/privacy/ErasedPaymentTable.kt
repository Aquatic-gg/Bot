package gg.aquatic.bot.privacy

import gg.aquatic.bot.punishment.PaymentRef
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.security.MessageDigest
import java.util.HexFormat

internal object ErasedPaymentTable : Table("erased_payments") {
    val digest = varchar("digest", 64)

    override val primaryKey = PrimaryKey(digest)

    fun contains(tx: JdbcTransaction, payment: PaymentRef): Boolean = tx.run {
        val key = "${payment.marketplace.name}:${payment.reference}"
        val hash = MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray())
        selectAll().where { digest eq HexFormat.of().formatHex(hash) }.any()
    }
}
