package gg.aquatic.bot.product

/**
 * Told that a product write has committed. It must return at once and not throw: it runs on the writer's path, and a
 * failing listener is logged and ignored, never turned into a failed write.
 */
fun interface ProductChangeListener {
    fun changed()

    companion object {
        val None = ProductChangeListener { }
    }
}
