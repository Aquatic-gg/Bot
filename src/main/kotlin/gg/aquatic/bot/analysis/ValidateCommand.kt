package gg.aquatic.bot.analysis

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

class ValidateCommand(
    private val guildId: Long,
    private val products: suspend () -> List<ProductView>,
    private val fetch: suspend (TextSource) -> AnalysisInput?,
    private val validate: suspend (String, String, String?, AnalysisInput) -> String,
) : SlashCommand {
    private val permits = Semaphore(2)
    private val logger = LoggerFactory.getLogger(ValidateCommand::class.java)

    override val data: SlashCommandData = Commands.slash("validate", "Check a YAML config privately against your plugin version")
        .setContexts(InteractionContextType.GUILD)
        .addOption(OptionType.STRING, "product", "Product slug", true)
        .addOption(OptionType.STRING, "version", "Exact plugin version", true)
        .addOption(OptionType.STRING, "path", "Relative config path, for example settings.yml")
        .addOption(OptionType.STRING, "yaml", "Paste YAML without secrets or code fences, or use attachment")
        .addOption(OptionType.ATTACHMENT, "attachment", "A .yml or .yaml file without secrets, up to 128 KiB")

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        event.deferReply(true).await()
        val answer = if (event.guild?.idLong != guildId) {
            "Use this command in the community server."
        } else {
            val file = event.getOption("attachment")?.asAttachment
            check(
                event.getOption("product")?.asString.orEmpty().trim().lowercase(),
                event.getOption("version")?.asString.orEmpty().trim(),
                event.getOption("path")?.asString,
                event.getOption("yaml")?.asString,
                file?.let { TextSource.Attachment(it.fileName, it.size.toLong(), it.url) },
            )
        }
        event.hook.editOriginal(answer).setAllowedMentions(emptyList()).await()
    }

    internal suspend fun check(
        slug: String,
        version: String,
        path: String?,
        yaml: String?,
        attachment: TextSource.Attachment?,
    ): String {
        if (slug.length !in 1..32 || version.isBlank() || version.length > 100) return "Provide a product slug and exact version."
        if (path != null && (path.isBlank() || path.length > 256)) return "Provide a relative config path."
        if ((yaml == null) == (attachment == null)) return "Paste YAML or attach a file, but not both."
        val source = when {
            yaml != null && yaml.isNotBlank() -> TextSource.Pasted(yaml)
            attachment != null && attachment.isYaml -> attachment
            else -> return "Paste non-empty YAML or attach a .yml or .yaml file."
        }
        if (!permits.tryAcquire()) return "Validation is busy. Please try again in a moment."
        return try {
            withTimeoutOrNull(10.seconds) {
                if (products().none { it.slug == slug && it.status == ProductStatus.ACTIVE }) {
                    return@withTimeoutOrNull "Choose an active product by its slug."
                }
                val input = fetch(source) ?: return@withTimeoutOrNull "Could not read the YAML. Try a UTF-8 text file."
                validate(slug, version, path ?: attachment?.name, input)
            } ?: UNAVAILABLE
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Upstream errors can contain private text. Keep them out of the command registry's failure log.
            logger.warn("Config validation failed ({})", failure.javaClass.simpleName)
            UNAVAILABLE
        } finally {
            permits.release()
        }
    }

    private companion object {
        const val UNAVAILABLE = "Validation is unavailable right now. Please try again later."
    }
}
