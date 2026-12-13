package gg.aquatic.bot.verify

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.awaitWithin
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/**
 * `/verify purchase` asks the marketplace's own provider about a purchase, `/verify manual` sends a proof to staff. Open to
 * every member; answers are private. The marketplaces `purchase` offers are the providers that are configured, so a new
 * provider needs no change here. [available] is false while the review channel is unfit.
 */
class VerifyCommand(
    private val providers: MarketplaceProviders,
    private val service: VerifyService,
    private val products: suspend () -> List<Product>,
    private val available: () -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : SlashCommand {
    private val logger = LoggerFactory.getLogger(VerifyCommand::class.java)

    override val data: SlashCommandData = Commands.slash("verify", "Proves that you bought a product")
        .setContexts(InteractionContextType.GUILD)
        .addSubcommands(subcommands())

    private fun subcommands(): List<SubcommandData> {
        val manual = SubcommandData("manual", "Sends proof of a purchase to staff").addOptions(
            marketplace(Marketplace.entries.toList(), "Where you bought it"),
            OptionData(OptionType.STRING, PRODUCT, "The product you bought", true, true),
            OptionData(OptionType.ATTACHMENT, PROOF, "A PNG, JPEG, WebP or PDF of the receipt", true),
            OptionData(OptionType.STRING, PAYMENT, "The payment or transaction id, if the receipt shows one").setMaxLength(MAX_PAYMENT),
            OptionData(OptionType.STRING, NOTE, "Anything staff should know").setMaxLength(MAX_NOTE),
        )
        if (providers.marketplaces.isEmpty()) return listOf(manual)
        val purchase = SubcommandData("purchase", "Checks your purchase with the marketplace and gives you access")
            .addOptions(marketplace(Marketplace.entries.filter { it in providers.marketplaces }, "Where you bought it"))
        return listOf(purchase, manual)
    }

    private fun marketplace(offered: List<Marketplace>, description: String) =
        OptionData(OptionType.STRING, MARKETPLACE, description, true).apply {
            offered.forEach { addChoice(VerifyText.marketplaceName(it), it.name) }
        }

    override suspend fun complete(event: CommandAutoCompleteInteractionEvent): List<Command.Choice> {
        if (event.focusedOption.name != PRODUCT) return emptyList()
        val needle = event.focusedOption.value.trim().take(OptionData.MAX_CHOICE_NAME_LENGTH).lowercase(Locale.ROOT)
        val active = awaitWithin(dispatcher, PRODUCT_BUDGET, logger, "The products for the verify autocomplete could not be read") { products() }
            ?: return emptyList()
        return active.filter { it.status == ProductStatus.ACTIVE }
            .filter { needle in it.name.lowercase(Locale.ROOT) || needle in it.slug }
            .map { Command.Choice(it.name.take(OptionData.MAX_CHOICE_NAME_LENGTH), it.slug) }
    }

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (event.guild == null) {
            event.reply(VerifyText.NOT_IN_SERVER).setEphemeral(true).await()
            return
        }
        val marketplace = Marketplace.entries.firstOrNull { it.name == event.getOption(MARKETPLACE)?.asString }
        if (!available() || marketplace == null) {
            event.reply(VerifyText.NOT_AVAILABLE).setEphemeral(true).await()
            return
        }
        when (event.subcommandName) {
            "purchase" -> purchase(event, marketplace)
            "manual" -> manual(event, marketplace)
            else -> event.reply(VerifyText.NOT_AVAILABLE).setEphemeral(true).await()
        }
    }

    private suspend fun purchase(event: SlashCommandInteractionEvent, marketplace: Marketplace) {
        val provider = providers[marketplace]
        if (provider == null) {
            event.reply(VerifyText.NOT_AVAILABLE).setEphemeral(true).await()
            return
        }
        event.replyModal(ClaimModal.build(marketplace, provider.prompt)).await()
    }

    private suspend fun manual(event: SlashCommandInteractionEvent, marketplace: Marketplace) {
        event.deferReply(true).await()
        val proof = event.getOption(PROOF)?.asAttachment
        val text = if (proof == null) {
            VerifyText.INVALID_PROOF
        } else {
            service.manual(
                event.user.idLong,
                marketplace,
                event.getOption(PRODUCT)?.asString.orEmpty().trim(),
                proof.fileName,
                proof.contentType,
                proof.size.toLong(),
                proof.url,
                event.getOption(PAYMENT)?.asString,
                event.getOption(NOTE)?.asString,
            )
        }
        event.hook.sendMessage(text).setAllowedMentions(emptySet()).await()
    }

    private companion object {
        const val MARKETPLACE = "marketplace"
        const val PRODUCT = "product"
        const val PROOF = "proof"
        const val PAYMENT = "payment"
        const val NOTE = "note"
        const val MAX_PAYMENT = 64
        const val MAX_NOTE = 300
        val PRODUCT_BUDGET = 2.seconds
    }
}
