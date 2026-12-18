package gg.aquatic.bot.audit

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.product.ProductCatalog
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData

/** Staff query of the audit history of a product, a license, a review or a user. Always ephemeral. */
class AuditCommand(private val log: AuditLog, private val products: ProductCatalog) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("audit", "Shows the recorded changes of a product, license, review or user").addSubcommands(
            SubcommandData("product", "Changes of a product")
                .addOption(OptionType.STRING, "slug", "The product slug, archived products included", true),
            SubcommandData("license", "Changes of a license").addOptions(idOption("id", "The license id")),
            SubcommandData("user", "Changes of a user and changes that affected them")
                .addOption(OptionType.USER, "user", "The member", true),
            SubcommandData("review", "Changes of a review").addOptions(idOption("id", "The review id")),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        // The query may take longer than Discord's 3 second window.
        event.deferReply(true).await()
        if (event.subcommandName == "product") {
            val slug = event.getOption("slug")?.asString.orEmpty().trim()
            val product = if (slug.isEmpty()) null else products.admin(slug)
            if (product == null) {
                event.hook.sendMessage("Unknown product.").await()
                return
            }
            event.hook.sendMessage(AuditFormatter.format(log.page(AuditTarget(AuditTargetKind.PRODUCT, product.id)))).await()
            return
        }
        val page = when (event.subcommandName) {
            "license" -> idOf(event)?.let { log.page(AuditTarget(AuditTargetKind.LICENSE, it)) }
            "review" -> idOf(event)?.let { log.page(AuditTarget(AuditTargetKind.REVIEW, it)) }
            "user" -> event.getOption("user")?.asUser?.let { log.pageOfUser(it.idLong) }
            else -> null
        }
        val text = if (page == null) "Missing or unknown option." else AuditFormatter.format(page)
        event.hook.sendMessage(text).await()
    }

    private fun idOf(event: SlashCommandInteractionEvent): Long? = event.getOption("id")?.asLong?.takeIf { it > 0 }

    private fun idOption(name: String, description: String) =
        OptionData(OptionType.INTEGER, name, description, true).setMinValue(1)
}
