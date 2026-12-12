package gg.aquatic.bot.app

import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.health.HealthCheck
import gg.aquatic.bot.http.HealthRoutes
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.http.HttpServer
import gg.aquatic.bot.persistence.Database
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import kotlin.concurrent.thread

/**
 * Composition root: the ordered service list below is the only place that knows every part.
 * Later features append their services, commands, routes and jobs here.
 */
class BotApplication(private val config: BotConfig) {
    private val logger = LoggerFactory.getLogger(BotApplication::class.java)

    private val database = Database(config)
    private val healthCheck = HealthCheck(mapOf("database" to database.probe))
    private val routes: List<HttpRoutes> = listOf(HealthRoutes(healthCheck))

    private val services: List<Service> = listOf(
        database,
        HttpServer(config.httpHost, config.httpPort, routes),
    )
    private val lifecycle = Lifecycle(services)

    /** Blocks until SIGTERM / SIGINT (exit code 0) or a failed start (exit code 1). */
    fun run(): Int = runBlocking {
        val main = coroutineContext.job
        thread(start = false, name = "bot-shutdown") {
            main.cancel()
            runBlocking { lifecycle.stop() }
        }.also { Runtime.getRuntime().addShutdownHook(it) }

        try {
            lifecycle.start()
            logger.info("Bot started")
            awaitCancellation()
        } catch (shutdown: CancellationException) {
            logger.info("Shutdown requested")
            0
        } catch (failure: Exception) {
            logger.error("Startup failed", failure)
            1
        }
    }
}
