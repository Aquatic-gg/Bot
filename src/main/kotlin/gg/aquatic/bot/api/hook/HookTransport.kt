package gg.aquatic.bot.api.hook

/** Sends one POST and returns the status code; any failure to get an answer is an exception. */
interface HookTransport : AutoCloseable {
    suspend fun post(url: String, headers: Map<String, String>, body: String): Int

    override fun close() {}
}
