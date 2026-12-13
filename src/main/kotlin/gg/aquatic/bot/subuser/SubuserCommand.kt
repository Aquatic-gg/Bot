package gg.aquatic.bot.subuser

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.text.LineCut
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData

/**
 * Any member shares a license they hold, and sees what is shared. There is no staff gate: what a member may do is decided
 * by the licenses they hold, which [SubuserService] checks on every call. Always ephemeral.
 */
class SubuserCommand(
    private val service: SubuserService,
    private val catalog: ProductCatalog,
) : SlashCommand {
    override val data: SlashCommandData = Commands.slash("subuser", "Shares your license with other members")
        .setContexts(InteractionContextType.GUILD)
        .addSubcommands(
            SubcommandData("add", "Invites a member to share your access to a product").addOptions(user("The member to invite"), product()),
            SubcommandData("remove", "Removes a subuser, or withdraws an invitation").addOptions(user("The subuser to remove"), product()),
            SubcommandData("list", "Shows who you share with and who shares with you"),
        )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        // The database and a private message may take longer than Discord's 3 second window.
        event.deferReply(true).await()
        event.hook.sendMessage(answer(event)).await()
    }

    private suspend fun answer(event: SlashCommandInteractionEvent): String {
        val caller = event.member?.idLong ?: return "This command only works in the server."
        return when (event.subcommandName) {
            "add" -> add(event, caller)
            "remove" -> remove(event, caller)
            "list" -> list(caller)
            else -> "Unknown command."
        }
    }

    private suspend fun add(event: SlashCommandInteractionEvent, caller: Long): String {
        val option = event.getOption(USER) ?: return MEMBER_PROBLEM
        if (option.asUser.isBot || option.asMember == null) return MEMBER_PROBLEM
        val product = catalog.admin(event.getOption(PRODUCT)?.asString.orEmpty().trim()) ?: return NOT_HOLDER
        val invitee = option.asUser.idLong
        val name = code(product.name)
        return when (val result = service.invite(caller, product.id, invitee)) {
            is InviteResult.Invited -> "Invited <@$invitee> to share $name. They have ${SubuserService.INVITE_LIFETIME.toDays()} days to accept in their private messages."
            is InviteResult.DeliveryUnconfirmed -> "Invited <@$invitee> to share $name, but Discord was slow to answer, so the message may arrive late. The invitation stays open for ${SubuserService.INVITE_LIFETIME.toDays()} days; remove it with `/subuser remove` to invite again."
            is InviteResult.Undeliverable -> "<@$invitee> does not accept private messages from this server, so the invitation could not be delivered and was cancelled."
            InviteResult.NotHolder -> NOT_HOLDER
            InviteResult.SelfInvite -> "You cannot invite yourself."
            InviteResult.Disabled -> "$name cannot be shared."
            InviteResult.InviteeIsHolder -> "<@$invitee> has a license of $name already."
            InviteResult.InviteeBlocked -> "<@$invitee> cannot be invited."
            InviteResult.AlreadyInvited -> "<@$invitee> has an invitation to $name waiting for an answer."
            InviteResult.AlreadySubuser -> "<@$invitee> already shares $name with you."
            is InviteResult.LimitReached -> "You already share $name with ${result.limit} member(s), the most it allows. Remove one first."
        }
    }

    private suspend fun remove(event: SlashCommandInteractionEvent, caller: Long): String {
        val option = event.getOption(USER) ?: return MEMBER_PROBLEM
        val product = catalog.admin(event.getOption(PRODUCT)?.asString.orEmpty().trim()) ?: return NOT_HOLDER
        val subuser = option.asUser.idLong
        val name = code(product.name)
        return when (val result = service.remove(caller, product.id, subuser)) {
            is RemoveResult.Removed ->
                if (result.hadAccess) "<@$subuser> no longer shares $name with you." else "The invitation to <@$subuser> was withdrawn."
            RemoveResult.NotSubuser -> "<@$subuser> does not share $name with you."
            is RemoveResult.QuotaReached ->
                "You removed ${result.limit} subuser(s) of $name in the last ${result.windowDays} days, the most it allows. Try again later."
        }
    }

    private suspend fun list(caller: Long): String {
        val overview = service.overview(caller)
        if (overview.shared.isEmpty() && overview.received.isEmpty()) return "You share nothing, and nothing is shared with you."
        val lines = mutableListOf<String>()
        if (overview.shared.isNotEmpty()) {
            lines += "**You share**"
            overview.shared.take(LIST_LINES).mapTo(lines) { LineCut.cut("${code(it.product)} with <@${it.subuserId}>, ${state(it.status)}", LINE) }
        }
        if (overview.received.isNotEmpty()) {
            lines += "**Shared with you**"
            overview.received.take(LIST_LINES).mapTo(lines) { LineCut.cut("${code(it.product)} by <@${it.holderId}>, ${state(it.status)}", LINE) }
        }
        return lines.joinToString("\n")
    }

    private fun state(status: SubuserStatus) = if (status == SubuserStatus.ACTIVE) "active" else "waiting for an answer"

    private fun code(text: String) = "`${LineCut.cut(text, NAME).replace('`', '\'')}`"

    private fun user(description: String) = OptionData(OptionType.USER, USER, description, true)

    private fun product() = OptionData(OptionType.STRING, PRODUCT, "The product's slug", true).setMaxLength(SLUG)

    private companion object {
        const val USER = "user"
        const val PRODUCT = "product"
        const val SLUG = 32
        const val NAME = 40
        const val LINE = 100
        const val LIST_LINES = 12
        const val MEMBER_PROBLEM = "Pick a member of this server who is not a bot."
        const val NOT_HOLDER = "You do not have a license of that product to share."
    }
}
