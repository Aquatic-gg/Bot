package gg.aquatic.bot.product

/** Told that a product's Discord role was changed or cleared; called only after that change has committed. */
fun interface ProductRoleListener {
    /** [oldRoleId] is the role the product had before, null when it had none. */
    suspend fun roleChanged(productId: Long, oldRoleId: Long?)

    companion object {
        val None = ProductRoleListener { _, _ -> }
    }
}
