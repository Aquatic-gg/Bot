package gg.aquatic.bot.faq

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.product.ProductView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/**
 * `/faq question:<text> [product] [public]`: posts an FAQ answer, ephemeral unless staff ask for a public one.
 * The product list comes from the registry, which is read within a 2 second budget so a slow database never
 * holds Discord's 3 second autocomplete window.
 */
class FaqCommand(
    private val catalog: FaqCatalog,
    private val publicProducts: suspend () -> List<ProductView>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : SlashCommand {
    private val logger = LoggerFactory.getLogger(FaqCommand::class.java)

    override val data: SlashCommandData = Commands.slash("faq", "Answers a frequently asked question")
        .setContexts(InteractionContextType.GUILD)
        .addOption(OptionType.STRING, QUESTION, "The question to answer", true, true)
        .addOption(OptionType.STRING, PRODUCT, "Narrow the questions to one product", false, true)
        .addOption(OptionType.BOOLEAN, PUBLIC, "Post the answer for everyone (staff only)", false)

    override suspend fun complete(event: CommandAutoCompleteInteractionEvent): List<Command.Choice> {
        val focused = event.focusedOption
        return when (focused.name) {
            QUESTION -> questionChoices(event.getOption(PRODUCT)?.asString, focused.value)
            PRODUCT -> productChoices(focused.value)
            else -> emptyList()
        }
    }

    internal fun questionChoices(product: String?, typed: String): List<Command.Choice> {
        val known = product?.takeIf { it in catalog.products() }
        return FaqSearch.choices(catalog.entries, known, typed)
    }

    internal suspend fun productChoices(typed: String): List<Command.Choice> {
        val needle = typed.trim().take(MAX_NAME).lowercase(Locale.ROOT)
        val active = loadProducts()
        val withEntries = catalog.products()
        val choices = if (active == null) {
            withEntries.map { Command.Choice(it.take(MAX_NAME), it) }
        } else {
            val general = if (FaqEntry.GENERAL in withEntries) listOf(Command.Choice("General", FaqEntry.GENERAL)) else emptyList()
            general + active.filter { it.slug in withEntries }.map { Command.Choice(it.name.take(MAX_NAME), it.slug) }
        }
        return choices.filter { needle in it.name.lowercase(Locale.ROOT) || needle in it.asString.lowercase(Locale.ROOT) }
            .take(OptionData.MAX_CHOICES)
    }

    private suspend fun loadProducts(): List<ProductView>? {
        val lookup = CoroutineScope(dispatcher).async { publicProducts() }
        return try {
            withTimeoutOrNull(PRODUCT_BUDGET) { lookup.await() }.also { if (it == null) lookup.cancel() }
        } catch (cancellation: CancellationException) {
            lookup.cancel()
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("FAQ product autocomplete could not read the products", failure)
            null
        }
    }

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        val typed = event.getOption(QUESTION)?.asString.orEmpty().trim()
        val entry = catalog.find(typed)
            ?: catalog.entries.firstOrNull { it.question.equals(typed, ignoreCase = true) }
        if (entry == null) {
            event.reply("No FAQ entry matches, pick one from the list.").setEphemeral(true).await()
            return
        }
        val wantsPublic = event.getOption(PUBLIC)?.asBoolean == true
        val public = wantsPublic && StaffGate.isStaff(event.member)
        event.reply(FaqText.answer(entry)).setEphemeral(!public).await()
        if (wantsPublic && !public) {
            event.hook.sendMessage("Only staff can post an answer publicly, so this one is only visible to you.")
                .setEphemeral(true).await()
        }
    }

    private companion object {
        const val QUESTION = "question"
        const val PRODUCT = "product"
        const val PUBLIC = "public"
        const val MAX_NAME = OptionData.MAX_CHOICE_NAME_LENGTH
        val PRODUCT_BUDGET = 2.seconds
    }
}
