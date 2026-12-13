package gg.aquatic.bot.showcase

/** The key under which a message is remembered; one slot holds exactly one message. */
object ShowcaseSlot {
    fun product(productId: Long): String = "product:$productId"
}
