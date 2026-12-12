package gg.aquatic.bot.product

import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.eq

/** Read side of the products. Customer-facing code uses [publicProducts] only; the rest is for staff. */
class ProductCatalog(private val database: Database) {
    /** Active products as the public read model, ordered by slug. Archived products are never in it. */
    suspend fun publicProducts(): List<ProductView> = database.transaction {
        ProductQueries.load(this, ProductTable.status eq ProductStatus.ACTIVE.name).map(Product::toView)
    }

    /** Every product including archived ones, ordered by slug. */
    suspend fun adminList(): List<Product> = database.transaction { ProductQueries.load(this) }

    suspend fun admin(slug: String): Product? = database.transaction {
        ProductQueries.load(this, ProductTable.slug eq slug).singleOrNull()
    }
}
