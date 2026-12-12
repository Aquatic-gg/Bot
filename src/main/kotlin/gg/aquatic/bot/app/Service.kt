package gg.aquatic.bot.app

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

interface Service {
    val name: String

    /** How long [stop] may take before the lifecycle gives up on this service and moves on. */
    val stopTimeout: Duration get() = 2.seconds

    suspend fun start()

    suspend fun stop()
}
