package gg.aquatic.bot.command

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.health.HealthCheck
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Staff-only status: gateway ping, readiness, uptime and build version. Always ephemeral. */
class HealthCommand(
    private val healthCheck: HealthCheck,
    private val gatewayPing: () -> Long,
    private val version: String,
) : SlashCommand {
    private val startedAt = TimeSource.Monotonic.markNow()

    override val data: SlashCommandData = Commands.slash("health", "Shows the bot's gateway, dependency and uptime status")
        .setContexts(InteractionContextType.GUILD)
        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER))

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        // Discord drops an interaction that is not acknowledged within 3 seconds; the probes may take longer.
        if (!StaffGate.requireStaff(event)) return
        event.deferReply(true).await()
        val report = healthCheck.report()
        val readiness = if (report.ready) "ready" else "not ready: ${report.failing.joinToString()}"
        val uptime: Duration = startedAt.elapsedNow()
        val text = "Gateway ping: ${gatewayPing()} ms\nStatus: $readiness\nUptime: $uptime\nVersion: $version"
        event.hook.sendMessage(text).await()
    }
}
