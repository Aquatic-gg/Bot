package gg.aquatic.bot.discord

import dev.minn.jda.ktx.coroutines.await
import dev.minn.jda.ktx.events.CoroutineEventManager
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.command.CommandRegistry
import gg.aquatic.bot.health.HealthProbe
import gg.aquatic.bot.panel.auth.MemberRoles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InvalidTokenException
import net.dv8tion.jda.api.hooks.IEventManager
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.ChunkingFilter
import net.dv8tion.jda.api.utils.MemberCachePolicy
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/**
 * Logs in with the Server Members intent only, syncs the guild's commands and routes
 * interactions to the [CommandRegistry]. A failed start releases its own connection, because a failed start is never stopped.
 *
 * [connect] builds and logs in the client around the given event manager; tests replace it.
 */
class DiscordService(
    private val token: String,
    private val guildId: Long,
    private val registry: CommandRegistry,
    private val onMemberJoin: suspend (Long) -> Unit = {},
    private val connect: (IEventManager) -> JDA = { manager -> defaultConnect(token, manager) },
) : Service {
    override val name: String = "discord"
    override val stopTimeout: KotlinDuration = 4.seconds

    private val logger = LoggerFactory.getLogger(DiscordService::class.java)

    @Volatile
    private var jda: JDA? = null
    private var scope: CoroutineScope? = null

    val probe: HealthProbe = HealthProbe { jda?.status == JDA.Status.CONNECTED }

    /** Gateway latency in milliseconds, or -1 while there is no connection. */
    fun gatewayPing(): Long = jda?.gatewayPing ?: -1

    /** The configured guild, or null before the login completes and after the stop. */
    fun guild(): Guild? = jda?.getGuildById(guildId)

    /**
     * The guild roles of [userId], read over REST on every call: the light client receives no member updates, so a
     * cached member would never notice a role change. Never blocks a thread.
     */
    suspend fun memberRoles(userId: Long): MemberRoles {
        val guild = jda?.getGuildById(guildId) ?: return MemberRoles.Unavailable
        return try {
            val member = withTimeoutOrNull(ROLE_LOOKUP_TIMEOUT) {
                guild.retrieveMemberById(userId).useCache(false).await()
            }
            if (member == null) {
                logger.warn("Reading the roles of user {} timed out after {}", userId, ROLE_LOOKUP_TIMEOUT)
                return MemberRoles.Unavailable
            }
            MemberRoles.Member(member.roles.map { it.idLong }.toSet())
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: ErrorResponseException) {
            if (failure.errorResponse == ErrorResponse.UNKNOWN_MEMBER || failure.errorResponse == ErrorResponse.UNKNOWN_USER) {
                MemberRoles.NotMember
            } else {
                logger.warn("Could not read the roles of user {}: {}", userId, failure.errorResponse)
                MemberRoles.Unavailable
            }
        } catch (failure: Exception) {
            logger.warn("Could not read the roles of user {}: {}", userId, failure.javaClass.simpleName)
            MemberRoles.Unavailable
        }
    }

    override suspend fun start() {
        val listenerScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, failure ->
                logger.error("Unhandled failure in a Discord event handler", failure)
            },
        )
        val manager = CoroutineEventManager(listenerScope)
        manager.listener<SlashCommandInteractionEvent> { registry.dispatch(it) }
        manager.listener<GuildMemberJoinEvent> { event ->
            if (event.guild.idLong == guildId && !event.user.isBot) onMemberJoin(event.user.idLong)
        }

        var client: JDA? = null
        try {
            val built = withContext(Dispatchers.IO) { connect(manager) }
            client = built
            runInterruptible(Dispatchers.IO) { built.awaitReady() }
            val guild = built.getGuildById(guildId)
                ?: throw IllegalStateException("DISCORD_GUILD_ID: the bot is not a member of that guild")
            guild.updateCommands().addCommands(registry.definitions()).await()
            logger.info("Discord ready, {} command(s) synced", registry.definitions().size)
            jda = built
            scope = listenerScope
        } catch (failure: Throwable) {
            client?.shutdownNow()
            listenerScope.cancel()
            throw startupFailure(failure)
        }
    }

    override suspend fun stop() {
        val client = jda ?: return
        jda = null
        runInterruptible(Dispatchers.IO) {
            client.shutdown()
            if (!client.awaitShutdown(Duration.ofSeconds(GRACEFUL_SECONDS))) {
                logger.warn("Discord did not shut down in {} s, forcing it", GRACEFUL_SECONDS)
                client.shutdownNow()
            }
        }
        scope?.cancel()
        scope = null
    }

    internal companion object {
        private const val GRACEFUL_SECONDS = 3L
        private val ROLE_LOOKUP_TIMEOUT: KotlinDuration = 10.seconds

        /**
         * JDA reports close code 4014 (privileged intent not enabled) only as the IllegalStateException `awaitReady`
         * throws once the session is shut down, carrying the reason text that names the disallowed intents.
         */
        fun startupFailure(failure: Throwable): Throwable = when {
            failure is InvalidTokenException -> IllegalStateException("DISCORD_TOKEN was rejected by Discord", failure)
            failure is IllegalStateException && failure.message.orEmpty().contains("intent", ignoreCase = true) ->
                IllegalStateException(
                    "Discord refused the login: enable \"Server Members Intent\" in the developer portal " +
                        "(Bot, Privileged Gateway Intents) and restart",
                    failure,
                )
            else -> failure
        }

        // JDA 6 has no GUILDS constant: JDABuilder always ORs the GUILDS bit into the identify payload, so the
        // GUILD_MEMBERS intent (privileged) is the only one added. Members are never cached or chunked: the reconciler
        // retrieves the ones it needs, and member joins arrive as events.
        private fun defaultConnect(token: String, manager: IEventManager): JDA =
            JDABuilder.createLight(token, listOf(GatewayIntent.GUILD_MEMBERS))
                .setMemberCachePolicy(MemberCachePolicy.NONE)
                .setChunkingFilter(ChunkingFilter.NONE)
                .setEventManager(manager)
                .setEnableShutdownHook(false)
                .build()
    }
}
