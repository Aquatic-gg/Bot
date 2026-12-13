package gg.aquatic.bot.app

import gg.aquatic.bot.audit.AuditCommand
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.AuditRetentionJob
import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.command.CommandRegistry
import gg.aquatic.bot.command.HealthCommand
import gg.aquatic.bot.discord.DiscordService
import gg.aquatic.bot.faq.FaqCatalog
import gg.aquatic.bot.faq.FaqCommand
import gg.aquatic.bot.health.HealthCheck
import gg.aquatic.bot.health.HealthProbe
import gg.aquatic.bot.http.HealthRoutes
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.http.HttpServer
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.panel.Panel
import gg.aquatic.bot.panel.audit.LoggingPanelAuditTrail
import gg.aquatic.bot.panel.auth.StaffDirectory
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductCommand
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.RoleGuard
import gg.aquatic.bot.reconcile.JdaGuildRoleGateway
import gg.aquatic.bot.reconcile.RoleReconcileJob
import gg.aquatic.bot.reconcile.RoleReconciler
import gg.aquatic.bot.schedule.JobScheduler
import gg.aquatic.bot.schedule.ScheduledJob
import gg.aquatic.bot.ticket.TicketGate
import gg.aquatic.bot.ticket.TicketModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.concurrent.thread

/**
 * Composition root: the ordered service list below is the only place that knows every part.
 * Later features append their services, commands, routes and jobs here.
 */
class BotApplication(private val config: BotConfig) {
    private val logger = LoggerFactory.getLogger(BotApplication::class.java)

    private val database = Database(config)

    // The health check and /health reach the Discord service through lambdas: it is built after them, from the registry they feed.
    private val healthCheck: HealthCheck = HealthCheck(mapOf("database" to database.probe, "gateway" to HealthProbe { discord.probe.check() }))

    // Off unless the panel environment group is set. The audit trail is the one place to plug in a persistent writer.
    private val panel: Panel? = config.panel?.let {
        Panel(it, StaffDirectory { userId -> discord.memberRoles(userId) }, LoggingPanelAuditTrail(), Clock.systemUTC())
    }
    private val routes: List<HttpRoutes> = listOfNotNull(HealthRoutes(healthCheck), panel?.routes)

    private val productCatalog = ProductCatalog(database)

    /** The bundled FAQ entries; the entry point for features that answer from them. */
    val faq: FaqCatalog = FaqCatalog.fromClasspath()

    // The reconciler is the ReconcileTrigger for every license writer built later: `LicenseStore(database, roleReconciler)`.
    // It is also told when a product's role changes. The gateway reaches Discord through a lambda: the service is built after it.
    private val roleReconciler = RoleReconciler(
        database,
        LicenseStore(database),
        JdaGuildRoleGateway { discord.guild() },
        config.customerRoleId,
    )

    // Off unless the ticket environment group is set. The gate is the one place a ticket ban plugs in.
    private val tickets: TicketModule? = config.tickets?.let {
        TicketModule(it, config.guildId, database, AuditedTransactions(database), productCatalog, { discord.guild() }, TicketGate.AllowAll)
    }

    private val commands: CommandRegistry = CommandRegistry().apply {
        tickets?.let { register(it.command) }
        register(HealthCommand(healthCheck, { discord.gatewayPing() }, BotApplication::class.java.`package`?.implementationVersion ?: "dev"))
        register(AuditCommand(AuditLog(database), productCatalog))
        register(FaqCommand(faq, productCatalog::publicProducts))
        register(
            ProductCommand(
                ProductService(AuditedTransactions(database), roleReconciler),
                productCatalog,
                RoleGuard(setOfNotNull(config.customerRoleId)),
            ),
        )
    }
    private val discord: DiscordService = DiscordService(
        config.discordToken,
        config.guildId,
        commands,
        onMemberJoin = roleReconciler::enqueue,
        onButton = { tickets?.interactions?.onButton(it) },
        onModal = { tickets?.interactions?.onModal(it) },
        onGuildMessage = { tickets?.interactions?.onMessage(it) },
        readMessages = tickets != null,
    )

    private val jobs: List<ScheduledJob> = listOfNotNull(
        config.auditRetentionDays?.let { AuditRetentionJob(database, it) },
        RoleReconcileJob(roleReconciler, config.reconcileIntervalMinutes),
        panel?.sweepJob,
    ) + tickets?.jobs.orEmpty()

    // The panel sits before the HTTP server, which therefore stops first and never serves a closed panel.
    private val services: List<Service> = listOfNotNull(
        database,
        panel,
        HttpServer(config.httpHost, config.httpPort, routes),
        discord,
        tickets,
        roleReconciler,
        JobScheduler(jobs),
    )
    private val lifecycle = Lifecycle(services)

    init {
        if (panel == null) logger.info("Panel disabled")
    }

    /**
     * Blocks until SIGTERM / SIGINT (returns 0) or a failed start (returns 1). The work runs in a child job that the
     * shutdown hook cancels, so the cancellation never fails [runBlocking] itself.
     */
    fun run(): Int = runBlocking {
        var exitCode = 0
        val work = launch {
            try {
                lifecycle.start()
                logger.info("Bot started")
                awaitCancellation()
            } catch (shutdown: CancellationException) {
                logger.info("Shutdown requested")
            } catch (failure: Exception) {
                logger.error("Startup failed", failure)
                exitCode = 1
            }
        }
        thread(start = false, name = "bot-shutdown") {
            work.cancel()
            runBlocking { lifecycle.stop() }
        }.also { Runtime.getRuntime().addShutdownHook(it) }

        work.join()
        exitCode
    }
}
