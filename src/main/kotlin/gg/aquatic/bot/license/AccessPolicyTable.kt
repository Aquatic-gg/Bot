package gg.aquatic.bot.license

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table

internal object AccessPolicyTable : Table("product_access_policy") {
    val productId = long("product_id").references(ProductTable.id)
    val graceHours = integer("grace_hours").default(0)
    val subuserRoleId = long("subuser_role_id").nullable().uniqueIndex()
    val subuserLimit = integer("subuser_limit").default(0)
    val swapLimit = integer("swap_limit").default(3)
    val swapWindowDays = integer("swap_window_days").default(30)

    override val primaryKey = PrimaryKey(productId)
}
