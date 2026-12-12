package gg.aquatic.bot.health

fun interface HealthProbe {
    /** True when the dependency works. A thrown exception or a timeout counts as failed. */
    suspend fun check(): Boolean
}
