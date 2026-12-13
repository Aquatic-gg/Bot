package gg.aquatic.bot.punishment

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.command.DurationInput
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.discord.MemberModeration
import gg.aquatic.bot.discord.ModerationResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData

/** Staff punishments of members. Always ephemeral; every punishment is audited with the invoking member and the typed reason. */
class PunishCommand(
    private val store: PunishmentStore,
    private val catalog: ProductCatalog,
    private val moderation: MemberModeration,
) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("punish", "Warns, mutes, restricts or blacklists a member").addOptions(
            OptionData(OptionType.USER, "user", "The member", true),
            OptionData(OptionType.STRING, "type", "What to do", true).addChoices(
                PunishmentType.entries.map { Command.Choice(it.name.lowercase().replace('_', '-'), it.name) },
            ),
            OptionData(OptionType.STRING, "reason", "Why, recorded in the audit log", true),
            OptionData(OptionType.STRING, PRODUCT, "Limit it to one product by its slug; leave out for every product"),
            OptionData(OptionType.STRING, DURATION, "How long, such as 12h, 7d or 4w; leave out for until pardoned (a mute needs one, 28d at most)"),
            OptionData(OptionType.STRING, MARKETPLACE, "Blacklist only: the marketplace of a payment to blacklist").addChoices(
                Marketplace.entries.map { Command.Choice(it.name.lowercase(), it.name) },
            ),
            OptionData(OptionType.STRING, PAYMENT_REF, "Blacklist only: the payment's reference on that marketplace"),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        // Writes go to the database and may take longer than Discord's 3 second window.
        event.deferReply(true).await()
        event.hook.sendMessage(answer(event)).await()
    }

    private suspend fun answer(event: SlashCommandInteractionEvent): String {
        val invoker = event.member ?: return "This command only works in the server."
        val staff = Actor.Staff(invoker.idLong)
        val reason = Reason.parse(event.getOption("reason")?.asString.orEmpty()) ?: return "The reason must be 3 to 500 characters."
        val option = event.getOption("user")
        val user = option?.asUser ?: return "Pick a member."
        if (user.isBot) return "Bots cannot be punished."
        if (user.idLong == staff.discordUserId) return "You cannot punish yourself."
        val member = option.asMember
        if (member?.hasPermission(Permission.ADMINISTRATOR) == true) return "Members with the Administrator permission cannot be punished."
        if (StaffGate.isStaff(member) && !invoker.hasPermission(Permission.ADMINISTRATOR)) return "Only an administrator can punish staff."
        val type = event.getOption("type")?.asString?.let { name -> PunishmentType.entries.firstOrNull { it.name == name } } ?: return "Unknown type."
        val duration = event.getOption(DURATION)?.asString?.let { DurationInput.parse(it) ?: return DURATION_PROBLEM }
        if (type == PunishmentType.MUTE) {
            if (duration == null) return "A mute needs a duration."
            if (duration > MemberModeration.MAX_TIMEOUT) return "A mute lasts 28 days at most, the longest timeout Discord allows."
            if (member == null) return "That member is not in the server, so they cannot be muted."
            if (!invoker.canInteract(member)) return "You cannot mute a member whose highest role is not below yours."
            if (event.guild?.selfMember?.canInteract(member) != true) return "The bot's highest role is not above that member's, so it cannot time them out."
        }
        val payment = when (val parsed = payment(event, type)) {
            is Parsed.Bad -> return parsed.problem
            is Parsed.Ok -> parsed.value
        }
        val product = event.getOption(PRODUCT)?.asString?.let { slug ->
            catalog.admin(slug.trim()) ?: return "Unknown product."
        }
        val request = PunishmentRequest(user.idLong, type, product?.id, duration, payment)
        return when (val result = store.create(staff, reason, request)) {
            is PunishResult.Created -> created(result, request, event)
            is PunishResult.AlreadyActive -> "<@${user.idLong}> already has this punishment active (#${result.punishmentId})."
            is PunishResult.PaymentAdded -> "<@${user.idLong}> is already blacklisted (#${result.punishmentId}); the payment was added to it."
            PunishResult.UnknownProduct -> "Unknown product."
            else -> "Nothing was recorded."
        }
    }

    private suspend fun created(result: PunishResult.Created, request: PunishmentRequest, event: SlashCommandInteractionEvent): String {
        val head = "Recorded ${request.type.name} #${result.punishment.id} for <@${request.userId}>"
        val effect = when {
            request.type.withholdsAccess -> "; access to ${if (request.productId == null) "every product" else "that product"} is withheld from them and ${result.subusers} subuser(s)"
            else -> ""
        }
        if (request.type != PunishmentType.MUTE) return "$head$effect."
        val timeout = moderation.timeout(request.userId, checkNotNull(request.duration), "Staff mute, punishment #${result.punishment.id}")
        return when (timeout) {
            ModerationResult.Applied -> "$head; the timeout is set."
            is ModerationResult.Denied -> "$head, but Discord refused the timeout: ${timeout.reason}. Set it by hand or pardon #${result.punishment.id}."
        }
    }

    private fun payment(event: SlashCommandInteractionEvent, type: PunishmentType): Parsed {
        val marketplace = event.getOption(MARKETPLACE)?.asString
        val reference = event.getOption(PAYMENT_REF)?.asString
        if (marketplace == null && reference == null) return Parsed.Ok(null)
        if (type != PunishmentType.BLACKLIST) return Parsed.Bad("A payment can only be blacklisted with the blacklist type.")
        if (marketplace == null || reference == null) return Parsed.Bad("Give both the marketplace and the payment reference.")
        val market = Marketplace.entries.firstOrNull { it.name == marketplace } ?: return Parsed.Bad("Unknown marketplace.")
        return PaymentRef.parse(market, reference)?.let { Parsed.Ok(it) }
            ?: Parsed.Bad("A payment reference is 1 to 64 letters, digits, underscores or dashes.")
    }

    private sealed interface Parsed {
        data class Ok(val value: PaymentRef?) : Parsed

        data class Bad(val problem: String) : Parsed
    }

    private companion object {
        const val PRODUCT = "product"
        const val DURATION = "duration"
        const val MARKETPLACE = "marketplace"
        const val PAYMENT_REF = "payment-ref"
        const val DURATION_PROBLEM = "The duration must look like 12h, 30d or 4w, between 1 hour and 3650 days."
    }
}
