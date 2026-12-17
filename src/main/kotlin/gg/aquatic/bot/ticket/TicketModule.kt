package gg.aquatic.bot.ticket

import gg.aquatic.bot.analysis.AnalysisModule
import gg.aquatic.bot.analysis.AnalysisRunner
import gg.aquatic.bot.analysis.log.LogAnalyzer
import gg.aquatic.bot.analysis.log.LogRuleCatalog
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.support.SupportHints
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.TicketConfig
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.reconcile.SubuserGrants
import gg.aquatic.bot.schedule.ScheduledJob
import gg.aquatic.bot.stats.StatsStore
import net.dv8tion.jda.api.entities.Guild
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * Every part of the ticket feature, built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once.
 * As a service it checks, once Discord is connected, that the bot may use the ticket channel; until that check passes
 * and whenever it fails, nobody can open a ticket and the reason is logged. The version hint reads the stored [stats].
 */
class TicketModule(
    private val config: TicketConfig,
    guildId: Long,
    database: Database,
    audited: AuditedTransactions,
    catalog: ProductCatalog,
    guild: () -> Guild?,
    punishments: PunishmentStore,
    grants: SubuserGrants,
    policies: AccessPolicyStore,
    stats: StatsStore,
    texts: AnalysisModule,
    operations: MemberOperations,
    transcripts: TranscriptStore,
    clock: Clock = Clock.systemUTC(),
) : Service {
    override val name: String = "tickets"

    private val logger = LoggerFactory.getLogger(TicketModule::class.java)

    @Volatile
    private var ready = false

    private val discord = JdaTicketDiscord(config.channelId, guild)
    private val priority = SupportPriority(LicenseStore(database), grants, policies)
    private val store = TicketStore(database, priority, punishments, config.maxOpen, clock)
    private val gate = TicketGate {
        if (ready) TicketGate.Decision.Allowed else TicketGate.Decision.Denied("Tickets are not available right now. Please ask a staff member.")
    }
    private val replies = TicketAnalysis(store, discord, texts.validator::validate)
    private val analysis = AnalysisRunner(
        fetch = texts.fetcher::fetch,
        analyzers = listOf(LogAnalyzer(LogRuleCatalog.fromClasspath())),
        post = replies::post,
        hints = SupportHints(),
        validate = replies::validate,
    )
    private val service = TicketService(
        store, audited, discord, gate, catalog,
        TranscriptWriter(transcripts, discord), config.supportRoleId, operations, VersionLookup(stats), analysis,
    )

    val interactions = TicketInteractions(service, guildId, config.channelId, config.supportRoleId, operations, analysis = analysis)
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
    }
}
