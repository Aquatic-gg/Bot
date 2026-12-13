package gg.aquatic.bot.expiry

/** One kind of due work of the [ExpiryJob]. A sweep claims what it does in the database, so a repeated or restarted run never repeats it. */
interface ExpirySweep {
    val name: String

    suspend fun run()
}
