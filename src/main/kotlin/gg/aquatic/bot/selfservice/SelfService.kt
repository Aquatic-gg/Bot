package gg.aquatic.bot.selfservice

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.CommandRegistry
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.health.HealthCheck
import gg.aquatic.bot.health.HealthReport
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.reconcile.AccessBlocks
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.container.Container
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import java.time.Clock

internal object SelfService {
    fun register(
        registry: CommandRegistry,
        database: Database,
        policies: AccessPolicyStore,
        health: HealthCheck,
        clock: Clock,
        guildId: Long,
        blocks: AccessBlocks,
    ) {
        val profiles = MemberProfiles(database, policies, clock, blocks)
        registry.register(PrivateCommand(guildId, "profile", "View your products, sharing and recent tickets") {
            profiles.read(it.idLong)
        })
        registry.register(PrivateCommand(guildId, "commands", "Find commands available to you") {
            overview(registry.definitions(), it)
        })
        registry.register(PrivateCommand(guildId, "status", "Check whether the bot is available") {
            status(health.report())
        })
    }

    internal fun overview(commands: List<SlashCommandData>, member: Member): String = buildString {
        append("## Available commands")
        for (command in commands.sortedBy { it.name }) {
            val required = command.defaultPermissions.permissionsRaw
            if (required != null && (required == 0L || !member.hasPermission(Permission.getPermissions(required)))) continue
            val row = "\n**/${command.name}** · ${command.description}"
            if (length + row.length > 3800) {
                append("\nMore commands are available in Discord’s command picker.")
                break
            }
            append(row)
        }
    }

    internal fun status(report: HealthReport): String = if (report.ready) {
        "## Service status\nThe bot is operational."
    } else {
        "## Service status\nSome features may be unavailable. Please try again later."
    }

    private class PrivateCommand(
        private val guildId: Long,
        name: String,
        description: String,
        private val content: suspend (Member) -> String,
    ) : SlashCommand {
        override val data: SlashCommandData = Commands.slash(name, description).setContexts(InteractionContextType.GUILD)

        override suspend fun execute(event: SlashCommandInteractionEvent) {
            event.deferReply(true).await()
            val member = event.member
            val text = if (event.guild?.idLong == guildId && member != null) {
                content(member)
            } else {
                "This command is unavailable here."
            }
            event.hook.editOriginalComponents(Container.of(TextDisplay.of(text)))
                .useComponentsV2()
                .setAllowedMentions(emptyList())
                .await()
        }
    }
}
