package gg.aquatic.bot.ticket

import gg.aquatic.bot.analysis.AnalysisRunner
import gg.aquatic.bot.analysis.log.LogAnalyzer
import gg.aquatic.bot.analysis.log.LogRuleCatalog
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.TicketConfig
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.schedule.ScheduledJob
import gg.aquatic.bot.stats.StatsStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import net.dv8tion.jda.api.entities.Guild
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * Every part of the ticket feature, built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once.
 * As a service it checks, once Discord is connected, that the bot may use the ticket channel; until that check passes
 * and whenever it fails, nobody can open a ticket and the reason is logged. The version hint reads the stored [stats]. On stop it cancels the log analyses, then closes the text fetcher\'s derived client and the analysis client.
 */
class TicketModule(
    private val config: TicketConfig,
    guildId: Long,
    database: Database,
    audited: AuditedTransactions,
    catalog: ProductCatalog,
    guild: () -> Guild?,
    gate: TicketGate,
    stats: StatsStore,
    clock: Clock = Clock.systemUTC(),
    private val client: HttpClient = analysisClient(),
) : Service {
    override val name: String = "tickets"

    private val logger = LoggerFactory.getLogger(TicketModule::class.java)

    @Volatile
    private var ready = false

    private val discord = JdaTicketDiscord(config.channelId, guild)
    private val store = TicketStore(database, SupportPriority(LicenseStore(database)), config.maxOpen, clock)
    private val transcripts = TranscriptStore(database)
    private val fetcher = TextFetcher(client)
    private val analysis = AnalysisRunner(
        fetch = fetcher::fetch,
        analyzers = listOf(LogAnalyzer(LogRuleCatalog.fromClasspath())),
        post = { threadId, text -> discord.post(threadId, text) },
    )
    private val service = TicketService(
        store, audited, discord, gateWhenReady(gate), catalog,
        TranscriptWriter(transcripts, discord), config.supportRoleId, VersionLookup(stats), analysis,
    )

    val interactions = TicketInteractions(service, guildId, config.channelId, config.supportRoleId, analysis = analysis)
    val command = TicketCommand(service, store, transcripts, clock)
    val jobs: List<ScheduledJob> = listOfNotNull(
        TicketLifecycleJob(store, service, config.inactivityWarnHours, config.inactivityCloseHours),
        config.transcriptRetentionDays?.let { TicketTranscriptRetentionJob(transcripts, it, clock) },
    )

    override suspend fun start() {
        val problems = discord.channelProblems()
        ready = problems.isEmpty()
        if (!ready) logger.error("Tickets stay closed: {}", problems.joinToString("; "))
    }

    override suspend fun stop() {
        analysis.stop()
        fetcher.close()
        client.close()
    }

    private fun gateWhenReady(inner: TicketGate) = TicketGate { userId ->
        if (ready) inner.check(userId) else TicketGate.Decision.Denied("Tickets are not available right now. Please ask a staff member.")
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 3_000L
        const val REQUEST_TIMEOUT_MILLIS = 5_000L

        fun analysisClient() = HttpClient(CIO) {
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS
                requestTimeoutMillis = REQUEST_TIMEOUT_MILLIS
            }
        }
    }
}
