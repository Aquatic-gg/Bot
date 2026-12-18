package gg.aquatic.bot.lookup

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The public identity of products, read for a whole page in one query. */
internal object ProductRefs {
    fun read(tx: JdbcTransaction, ids: Collection<Long>): Map<Long, UserProfile.ProductRef> = tx.run {
        val distinct = ids.toSet()
        if (distinct.isEmpty()) return@run emptyMap()
        ProductTable.selectAll().where { ProductTable.id inList distinct }
            .associate { it[ProductTable.id] to UserProfile.ProductRef(it[ProductTable.id], it[ProductTable.slug], it[ProductTable.name]) }
    }

    /** A product row that is gone still has an id to show. */
    fun of(refs: Map<Long, UserProfile.ProductRef>, productId: Long): UserProfile.ProductRef =
        refs[productId] ?: UserProfile.ProductRef(productId, "", "")
}
