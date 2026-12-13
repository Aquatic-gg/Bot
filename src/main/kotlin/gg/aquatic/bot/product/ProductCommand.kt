package gg.aquatic.bot.product

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData

/** Staff management of the product catalog. Always ephemeral; every write is audited with the invoking member and the typed reason. */
class ProductCommand(
    private val service: ProductService,
    private val catalog: ProductCatalog,
    private val roles: RoleGuard = RoleGuard(),
) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("product", "Manages the product catalog").addSubcommands(
            SubcommandData("add", "Adds a product").addOptions(
                text("slug", "Short unique name, such as my-plugin"),
                text("name", "Display name"),
                text("reason", "Why, recorded in the audit log"),
                OptionData(OptionType.ROLE, ROLE, "Role given to license holders"),
                OptionData(OptionType.CHANNEL, CATEGORY, "Ticket category").setChannelTypes(ChannelType.CATEGORY),
                OptionData(OptionType.STRING, VERSION_SOURCE, "SpigotMC, BuiltByBit, Modrinth or GitHub page or API URL the stats are read from"),
                OptionData(OptionType.STRING, SUPPORTED_VERSIONS, "Supported game versions, such as 1.20-1.21.x"),
                bstatsId("bStats plugin id the server and player numbers are read from"),
                OptionData(OptionType.STRING, GITHUB_REPO, "GitHub repository whose releases are announced, owner/name"),
                OptionData(OptionType.ROLE, PING_ROLE, "Role members opt in to for release pings"),
            ),
            SubcommandData("edit", "Changes a product").addOptions(
                text("slug", "The product to change"),
                text("reason", "Why, recorded in the audit log"),
                OptionData(OptionType.STRING, "new-slug", "New slug (refused once licenses exist)"),
                OptionData(OptionType.STRING, "name", "New display name"),
                OptionData(OptionType.ROLE, ROLE, "New role"),
                OptionData(OptionType.CHANNEL, CATEGORY, "New ticket category").setChannelTypes(ChannelType.CATEGORY),
                OptionData(OptionType.STRING, VERSION_SOURCE, "New version source URL"),
                OptionData(OptionType.STRING, SUPPORTED_VERSIONS, "New supported versions"),
                bstatsId("New bStats plugin id"),
                OptionData(OptionType.STRING, GITHUB_REPO, "New GitHub repository, owner/name"),
                OptionData(OptionType.ROLE, PING_ROLE, "New release ping role"),
                OptionData(OptionType.STRING, CLEAR, "A field to empty").addChoices(CLEARABLE.map { Command.Choice(it, it) }),
            ),
            SubcommandData("remove", "Archives a product; licenses and history stay").addOptions(
                text("slug", "The product to archive"),
                text("reason", "Why, recorded in the audit log"),
            ),
            SubcommandData("list", "Lists every product, archived ones included"),
        ).addSubcommandGroups(
            SubcommandGroupData("listing", "Where a product is sold").addSubcommands(
                SubcommandData("set", "Adds or replaces the listing on a marketplace").addOptions(
                    text("slug", "The product"),
                    marketplace(),
                    text("url", "Listing URL on that marketplace"),
                    text("price", "Price such as 9.99"),
                    OptionData(OptionType.STRING, "currency", "Currency", true)
                        .addChoices(ListingCurrency.entries.map { Command.Choice(it.name, it.name) }),
                    text("reason", "Why, recorded in the audit log"),
                ),
                SubcommandData("remove", "Removes the listing on a marketplace").addOptions(
                    text("slug", "The product"),
                    marketplace(),
                    text("reason", "Why, recorded in the audit log"),
                ),
            ),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        // Writes and reads go to the database and may take longer than Discord's 3 second window.
        event.deferReply(true).await()
        event.hook.sendMessage(answer(event)).await()
    }

    private suspend fun answer(event: SlashCommandInteractionEvent): String {
        if (event.subcommandName == "list" && event.subcommandGroup == null) {
            return ProductListFormatter.format(catalog.adminList())
        }
        val staff = event.member?.idLong?.let(Actor::Staff) ?: return "This command only works in the server."
        val reason = Reason.parse(string(event, "reason").orEmpty()) ?: return "The reason must be 3 to 500 characters."
        return when (event.subcommandGroup to event.subcommandName) {
            null to "add" -> add(event, staff, reason)
            null to "edit" -> edit(event, staff, reason)
            null to "remove" -> service.archive(staff, reason, slug(event)).describe { "Archived ${code(it.slug)}." }
            "listing" to "set" -> listingSet(event, staff, reason)
            "listing" to "remove" -> {
                val marketplace = marketplace(event) ?: return "Unknown marketplace."
                service.removeListing(staff, reason, slug(event), marketplace)
                    .describe { "Removed the ${marketplace.name.lowercase()} listing of ${code(it.slug)}." }
            }
            else -> "Unknown command."
        }
    }

    private suspend fun add(event: SlashCommandInteractionEvent, staff: Actor.Staff, reason: Reason): String {
        optionProblem(event)?.let { return it }
        val input = ProductRules.input(
            slug(event),
            string(event, "name").orEmpty(),
            event.getOption(ROLE)?.asRole?.idLong,
            event.getOption(CATEGORY)?.asChannel?.idLong,
            string(event, VERSION_SOURCE),
            string(event, SUPPORTED_VERSIONS),
            event.getOption(BSTATS_ID)?.asLong?.let(::bstatsValue),
            string(event, GITHUB_REPO),
            event.getOption(PING_ROLE)?.asRole?.idLong,
        )
        return when (input) {
            is Validation.Invalid -> input.message
            is Validation.Valid -> service.create(staff, reason, input.value).describe { "Added ${code(it.slug)}." }
        }
    }

    private suspend fun edit(event: SlashCommandInteractionEvent, staff: Actor.Staff, reason: Reason): String {
        optionProblem(event)?.let { return it }
        val cleared = string(event, CLEAR)
        for (field in CLEARABLE) {
            if (cleared == field && event.getOption(field) != null) return "Cannot set and clear $field in one edit."
        }
        val patch = ProductRules.patch(
            string(event, "new-slug"),
            string(event, "name"),
            change(event.getOption(ROLE)?.asRole?.idLong, cleared == ROLE),
            change(event.getOption(CATEGORY)?.asChannel?.idLong, cleared == CATEGORY),
            change(string(event, VERSION_SOURCE), cleared == VERSION_SOURCE),
            change(string(event, SUPPORTED_VERSIONS), cleared == SUPPORTED_VERSIONS),
            change(event.getOption(BSTATS_ID)?.asLong?.let(::bstatsValue), cleared == BSTATS_ID),
            change(string(event, GITHUB_REPO), cleared == GITHUB_REPO),
            change(event.getOption(PING_ROLE)?.asRole?.idLong, cleared == PING_ROLE),
        )
        return when (patch) {
            is Validation.Invalid -> patch.message
            is Validation.Valid -> service.update(staff, reason, slug(event), patch.value)
                .describe { "Updated ${code(it.slug)}." }
        }
    }

    private suspend fun listingSet(event: SlashCommandInteractionEvent, staff: Actor.Staff, reason: Reason): String {
        val marketplace = marketplace(event) ?: return "Unknown marketplace."
        val input = ProductRules.listing(marketplace, string(event, "url").orEmpty(), string(event, "price").orEmpty(), string(event, "currency").orEmpty())
        return when (input) {
            is Validation.Invalid -> input.message
            is Validation.Valid -> service.setListing(staff, reason, slug(event), input.value)
                .describe { "Set the ${marketplace.name.lowercase()} listing of ${code(it.slug)}." }
        }
    }

    /** The first problem with a role or category option, or null when none is given or all are acceptable. */
    private fun optionProblem(event: SlashCommandInteractionEvent): String? {
        for (name in listOf(ROLE, PING_ROLE)) {
            event.getOption(name)?.asRole?.let { role ->
                val self = event.guild?.selfMember ?: return "This command only works in the server."
                val invoker = event.member ?: return "This command only works in the server."
                roles.problem(role, self, invoker)?.let { return it }
            }
        }
        event.getOption(CATEGORY)?.asChannel?.let { channel ->
            if (channel.type != ChannelType.CATEGORY) return "The ticket category must be a category."
        }
        return null
    }

    private fun <T> change(value: T?, clear: Boolean): Change<T> = when {
        clear -> Change.To(null)
        value != null -> Change.To(value)
        else -> Change.Keep
    }

    private fun <T> ProductResult<T>.describe(done: (T) -> String): String = when (this) {
        is ProductResult.Ok -> done(value)
        is ProductResult.Rejected -> when (val failure = error) {
            is ProductError.SlugTaken -> "The slug ${code(failure.slug)} is already used by a product."
            is ProductError.SlugLocked -> "${code(failure.slug)} has licenses, so its slug can no longer change."
            is ProductError.RoleTaken -> "That role already belongs to another product."
            is ProductError.PingRoleTaken -> "That role is already a ping role, a product role, a subuser role or a retired role."
            ProductError.SameRoles -> "The ping role must differ from the product role."
            is ProductError.GithubRepoTaken -> "The repository ${code(failure.githubRepo)} already belongs to another product."
            is ProductError.NotFound -> "Unknown product ${code(failure.slug)}."
            is ProductError.AlreadyArchived -> "${code(failure.slug)} is already archived."
            is ProductError.ListingMissing -> "${code(failure.slug)} has no ${failure.marketplace.name.lowercase()} listing."
            ProductError.NothingToChange -> "Nothing to change: every field already has that value."
        }
    }

    private fun slug(event: SlashCommandInteractionEvent): String = string(event, "slug").orEmpty().trim()

    private fun string(event: SlashCommandInteractionEvent, name: String): String? = event.getOption(name)?.asString

    private fun marketplace(event: SlashCommandInteractionEvent): Marketplace? =
        Marketplace.entries.firstOrNull { it.name == string(event, "marketplace") }

    private fun code(text: String) = "`${text.replace('`', '\'')}`"

    private fun text(name: String, description: String) = OptionData(OptionType.STRING, name, description, true)

    private fun bstatsId(description: String) = OptionData(OptionType.INTEGER, BSTATS_ID, description)
        .setRequiredRange(1, ProductRules.MAX_BSTATS_ID.toLong())

    /** A value outside the Int range cannot be a valid id; the rules then refuse the clamped number. */
    private fun bstatsValue(value: Long): Int = value.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    private fun marketplace() = OptionData(OptionType.STRING, "marketplace", "Marketplace", true)
        .addChoices(Marketplace.entries.map { Command.Choice(it.name.lowercase(), it.name) })

    private companion object {
        const val ROLE = "role"
        const val CATEGORY = "category"
        const val VERSION_SOURCE = "version-source"
        const val SUPPORTED_VERSIONS = "supported-versions"
        const val BSTATS_ID = "bstats-id"
        const val GITHUB_REPO = "github-repo"
        const val PING_ROLE = "ping-role"
        const val CLEAR = "clear"
        val CLEARABLE = listOf(ROLE, CATEGORY, VERSION_SOURCE, SUPPORTED_VERSIONS, BSTATS_ID, GITHUB_REPO, PING_ROLE)
    }
}
