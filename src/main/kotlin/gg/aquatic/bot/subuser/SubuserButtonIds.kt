package gg.aquatic.bot.subuser

/** The custom ids of the invitation buttons: `subuser:accept:<grant id>` and `subuser:decline:<grant id>`. */
object SubuserButtonIds {
    const val PREFIX = "subuser"
    const val ACCEPT = "accept"
    const val DECLINE = "decline"

    private const val MAX_DIGITS = 18

    fun accept(grantId: Long) = "$PREFIX:$ACCEPT:$grantId"

    fun decline(grantId: Long) = "$PREFIX:$DECLINE:$grantId"

    /** The action and grant id of a payload (what follows `subuser:`), or null unless it is exactly `accept|decline:<positive number>`. */
    fun parse(payload: String): Pair<String, Long>? {
        val parts = payload.split(':')
        if (parts.size != 2) return null
        val (action, number) = parts
        if (action != ACCEPT && action != DECLINE) return null
        if (number.isEmpty() || number.length > MAX_DIGITS || !number.all { it in '0'..'9' }) return null
        val id = number.toLong()
        return if (id > 0) action to id else null
    }
}
