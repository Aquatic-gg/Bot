package gg.aquatic.bot.showcase

/** The key under which a message is remembered; one slot holds exactly one message. */
object ShowcaseSlot {
    /** The message that opens the release ping menu. */
    const val PING_MENU = "ping-menu"

    fun product(productId: Long): String = "product:$productId"
}
