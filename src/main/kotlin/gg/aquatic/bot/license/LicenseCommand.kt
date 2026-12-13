package gg.aquatic.bot.license

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.command.DurationInput
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.RoleGuard
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData

/** Staff handling of licenses and the per-product access policy. Always ephemeral; every action is audited with the invoking member and the typed reason. */
class LicenseCommand(
    private val service: LicenseService,
    private val catalog: ProductCatalog,
    private val roles: RoleGuard = RoleGuard(),
) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("license", "Grants, revokes and extends licenses by hand").addSubcommands(
            SubcommandData("grant", "Gives a member a license").addOptions(
                user("The member who gets the license"),
                product(),
                reason(),
                OptionData(OptionType.STRING, DURATION, "How long it lasts, such as 30d, 12h or 4w; leave out for no expiry"),
            ),
            SubcommandData("revoke", "Revokes a member's licenses of a product, subusers included").addOptions(
                user("The member whose licenses end"),
                product(),
                reason(),
            ),
            SubcommandData("extend", "Moves the expiry of a member's license later").addOptions(
                user("The license holder"),
                product(),
                OptionData(OptionType.STRING, DURATION, "How much longer, such as 30d, 12h or 4w", true),
                reason(),
            ),
            SubcommandData("policy", "Sets grace, subuser role and limits of a product").addOptions(
                product(),
                reason(),
                number(GRACE, "Hours a license keeps its access after it expires", AccessPolicy.GRACE_HOURS),
                OptionData(OptionType.ROLE, SUBUSER_ROLE, "Role given to subusers of this product"),
                OptionData(OptionType.BOOLEAN, CLEAR_SUBUSER_ROLE, "Remove the subuser role"),
                number(SUBUSER_LIMIT, "Subusers one license can have", AccessPolicy.SUBUSER_LIMIT),
                number(SWAP_LIMIT, "Subusers a holder can remove within the window", AccessPolicy.SWAP_LIMIT),
                number(SWAP_WINDOW, "Days of that window", AccessPolicy.SWAP_WINDOW_DAYS),
            ),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        // Writes go to the database and may take longer than Discord's 3 second window.
        event.deferReply(true).await()
        event.hook.sendMessage(answer(event)).await()
    }

    private suspend fun answer(event: SlashCommandInteractionEvent): String {
        val staff = event.member?.idLong?.let(Actor::Staff) ?: return "This command only works in the server."
        val reason = Reason.parse(string(event, "reason").orEmpty()) ?: return "The reason must be 3 to 500 characters."
        val product = catalog.admin(string(event, "product").orEmpty().trim()) ?: return "Unknown product."
        return when (event.subcommandName) {
            "grant" -> grant(event, staff, reason, product)
            "revoke" -> holder(event)?.let { describe(service.revoke(staff, reason, product.id, it), product, it) }
                ?: HOLDER_PROBLEM
            "extend" -> extend(event, staff, reason, product)
            "policy" -> policy(event, staff, reason, product)
            else -> "Unknown command."
        }
    }

    private suspend fun grant(event: SlashCommandInteractionEvent, staff: Actor.Staff, reason: Reason, product: Product): String {
        val holder = holder(event) ?: return HOLDER_PROBLEM
        if (holder == staff.discordUserId) return SELF_PROBLEM
        val duration = string(event, DURATION)?.let { DurationInput.parse(it) ?: return DURATION_PROBLEM }
        return describe(service.grant(staff, reason, product.id, holder, duration), product, holder)
    }

    private suspend fun extend(event: SlashCommandInteractionEvent, staff: Actor.Staff, reason: Reason, product: Product): String {
        val holder = holder(event) ?: return HOLDER_PROBLEM
        if (holder == staff.discordUserId) return SELF_PROBLEM
        val duration = DurationInput.parse(string(event, DURATION).orEmpty()) ?: return DURATION_PROBLEM
        return describe(service.extend(staff, reason, product.id, holder, duration), product, holder)
    }

    private suspend fun policy(event: SlashCommandInteractionEvent, staff: Actor.Staff, reason: Reason, product: Product): String {
        val role = event.getOption(SUBUSER_ROLE)?.asRole
        val clear = event.getOption(CLEAR_SUBUSER_ROLE)?.asBoolean == true
        if (role != null && clear) return "Cannot set and remove the subuser role in one change."
        if (role != null) {
            val self = event.guild?.selfMember ?: return "This command only works in the server."
            val invoker = event.member ?: return "This command only works in the server."
            roles.problem(role, self, invoker)?.let { return it }
        }
        val patch = AccessPolicyPatch(
            graceHours = int(event, GRACE),
            subuserRoleId = if (clear) Change.To(null) else role?.idLong?.let { Change.To(it) } ?: Change.Keep,
            subuserLimit = int(event, SUBUSER_LIMIT),
            swapLimit = int(event, SWAP_LIMIT),
            swapWindowDays = int(event, SWAP_WINDOW),
        )
        if (patch.isEmpty) return "Nothing to change: give at least one setting."
        patch.problem()?.let { return it }
        val name = code(product.slug)
        return when (val change = service.setPolicy(staff, reason, product.id, patch)) {
            is AccessPolicyChange.Changed -> "Updated the access policy of $name: ${summary(change.policy)}."
            is AccessPolicyChange.Unchanged -> "Nothing to change: $name already has ${summary(change.policy)}."
            is AccessPolicyChange.RoleTaken -> "That role already belongs to a product or to the subusers of another product."
            AccessPolicyChange.MissingProduct -> "Unknown product."
        }
    }

    private fun describe(result: LicenseResult, product: Product, holder: Long): String {
        val name = code(product.slug)
        return when (result) {
            is LicenseResult.Granted -> {
                val expiry = result.license.expiresAt?.let { "until <t:${it.epochSecond}:F>" } ?: "with no expiry"
                "Granted <@$holder> a license of $name $expiry."
            }
            is LicenseResult.Revoked ->
                "Revoked ${result.licenses} license(s) of <@$holder> for $name; ${result.subusersEnded} subuser(s) lost access."
            is LicenseResult.Extended -> "Extended the license of <@$holder> for $name to <t:${result.expiresAt.epochSecond}:F>."
            LicenseResult.UnknownProduct -> "Unknown product."
            LicenseResult.AlreadyGranting -> "<@$holder> already has a license of $name that gives access."
            LicenseResult.NothingToRevoke -> "<@$holder> has no license of $name left to revoke."
            LicenseResult.NoLicense -> "<@$holder> has no active license of $name."
            LicenseResult.NoExpiry -> "The license of <@$holder> for $name does not expire, so there is nothing to extend."
            LicenseResult.SelfAction -> SELF_PROBLEM
        }
    }

    private fun summary(policy: AccessPolicy): String =
        "grace ${policy.graceHours}h, subuser role ${policy.subuserRoleId?.let { "<@&$it>" } ?: "none"}, " +
            "subuser limit ${policy.subuserLimit}, swap ${policy.swapLimit} per ${policy.swapWindowDays} days"

    /** The member option, or null when it is missing or a bot. */
    private fun holder(event: SlashCommandInteractionEvent): Long? =
        event.getOption("user")?.asUser?.takeIf { !it.isBot }?.idLong

    private fun int(event: SlashCommandInteractionEvent, name: String): Int? =
        event.getOption(name)?.asLong?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()

    private fun string(event: SlashCommandInteractionEvent, name: String): String? = event.getOption(name)?.asString

    private fun code(text: String) = "`${text.replace('`', '\'')}`"

    private fun user(description: String) = OptionData(OptionType.USER, "user", description, true)

    private fun product() = OptionData(OptionType.STRING, "product", "The product's slug", true)

    private fun reason() = OptionData(OptionType.STRING, "reason", "Why, recorded in the audit log", true)

    private fun number(name: String, description: String, bounds: IntRange) =
        OptionData(OptionType.INTEGER, name, description).setRequiredRange(bounds.first.toLong(), bounds.last.toLong())

    private companion object {
        const val DURATION = "duration"
        const val GRACE = "grace-hours"
        const val SUBUSER_ROLE = "subuser-role"
        const val CLEAR_SUBUSER_ROLE = "clear-subuser-role"
        const val SUBUSER_LIMIT = "subuser-limit"
        const val SWAP_LIMIT = "swap-limit"
        const val SWAP_WINDOW = "swap-window-days"
        const val HOLDER_PROBLEM = "Pick a member who is not a bot."
        const val SELF_PROBLEM = "You cannot grant or extend your own license; ask another staff member."
        const val DURATION_PROBLEM = "The duration must look like 12h, 30d or 4w, between 1 hour and 3650 days."
    }
}
