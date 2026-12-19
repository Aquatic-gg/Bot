package gg.aquatic.bot.assets.command

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.assets.AssetPolicy
import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.awaitWithin
import gg.aquatic.bot.product.Product
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.selections.SelectOption
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/**
 * `/assets [product]` lists the free assets of the products the member holds, with what unlocks the locked ones. Open to every
 * member, guild only, and answered privately; the choice of one asset and the download are [AssetSelect] and [AssetButtons].
 */
class AssetsCommand(
    private val assets: AssetStore,
    private val products: suspend () -> List<Product>,
    private val clock: Clock = Clock.systemUTC(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : SlashCommand {
    private val logger = LoggerFactory.getLogger(AssetsCommand::class.java)

    override val data: SlashCommandData = Commands.slash("assets", "Lists the free assets of the products you own")
        .setContexts(InteractionContextType.GUILD)
        .addOptions(OptionData(OptionType.STRING, PRODUCT, "Only the assets of this product", false, true).setMaxLength(MAX_SLUG))

    override suspend fun complete(event: CommandAutoCompleteInteractionEvent): List<Command.Choice> {
        if (event.focusedOption.name != PRODUCT) return emptyList()
        val needle = event.focusedOption.value.trim().take(OptionData.MAX_CHOICE_NAME_LENGTH).lowercase(Locale.ROOT)
        val member = event.user.idLong
        val visible = awaitWithin(dispatcher, BUDGET, logger, "The products for the assets autocomplete could not be read") {
            val now = clock.instant()
            val held = assets.listFor(member).filter { it.decision(now) != AssetPolicy.Decision.Hidden }.map { it.asset.productId }.toSet()
            products().filter { it.id in held }
        } ?: return emptyList()
        return visible
            .filter { needle in it.name.lowercase(Locale.ROOT) || needle in it.slug }
            .take(MAX_CHOICES)
            .map { Command.Choice(it.name.take(OptionData.MAX_CHOICE_NAME_LENGTH), it.slug) }
    }

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (event.guild == null) {
            event.reply(AssetText.NOT_IN_SERVER).setEphemeral(true).await()
            return
        }
        event.deferReply(true).await()
        val all = products()
        val slug = event.getOption(PRODUCT)?.asString?.trim().orEmpty()
        val product = if (slug.isEmpty()) null else all.firstOrNull { it.slug == slug }
        if (slug.isNotEmpty() && product == null) {
            event.hook.sendMessage(AssetText.UNKNOWN_PRODUCT).await()
            return
        }
        val now = clock.instant()
        val shown = assets.listFor(event.user.idLong, product?.id)
            .mapNotNull { candidate -> candidate.decision(now).takeIf { it != AssetPolicy.Decision.Hidden }?.let { candidate.asset to AssetText.marker(it, candidate.asset) } }
            .take(MAX_ASSETS)
        if (shown.isEmpty()) {
            event.hook.sendMessage(AssetText.NONE).await()
            return
        }
        val names = all.associate { it.id to it.name }
        val menu = StringSelectMenu.create("${AssetButtons.PREFIX}:${AssetSelect.PICK}")
            .setPlaceholder("Choose an asset")
            .addOptions(
                shown.map { (asset, marker) ->
                    SelectOption.of(asset.title.take(OPTION_LIMIT), asset.id.toString())
                        .withDescription("${names[asset.productId].orEmpty()} - $marker".take(OPTION_LIMIT))
                },
            )
            .build()
        event.hook.sendMessage(AssetText.listing(shown.map { (asset, marker) -> AssetText.line(asset, marker) }))
            .setAllowedMentions(emptySet())
            .setComponents(ActionRow.of(menu))
            .await()
    }

    private companion object {
        const val PRODUCT = "product"
        const val MAX_SLUG = 64
        const val MAX_ASSETS = 25
        const val MAX_CHOICES = 25
        const val OPTION_LIMIT = 100
        val BUDGET = 2.seconds
    }
}
