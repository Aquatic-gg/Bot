package gg.aquatic.bot.support

import gg.aquatic.bot.analysis.AnalysisRunner
import gg.aquatic.bot.analysis.log.LogAnalyzer
import gg.aquatic.bot.analysis.log.LogRuleCatalog
import gg.aquatic.bot.analysis.source.SourceExtractor
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.app.Service
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.events.message.MessageReceivedEvent

internal class HelpForums(
    private val guildId: Long,
    private val parents: Set<Long>,
    fetcher: TextFetcher,
    private val send: suspend (ThreadChannel, String) -> Unit = HintMessage::send,
    private val guild: () -> Guild?,
) : Service {
    override val name = "help forums"
    private val recent = LinkedHashSet<Long>()
    private val runner = AnalysisRunner(
        fetch = fetcher::fetch,
        analyzers = listOf(LogAnalyzer(LogRuleCatalog.fromClasspath())),
        hints = SupportHints(),
        post = { id, text ->
            val thread = guild()?.takeIf { it.idLong == guildId }?.getThreadChannelById(id)
            if (thread != null && accepts(thread)) send(thread, text)
        },
    )

    override suspend fun start() = Unit
    override suspend fun stop() = runner.stop()

    fun onMessage(event: MessageReceivedEvent) {
        if (!event.isFromGuild || event.guild.idLong != guildId || event.author.isBot || event.isWebhookMessage) return
        if (event.channelType != ChannelType.GUILD_PUBLIC_THREAD) return
        val thread = event.channel.asThreadChannel()
        if (!accepts(thread) || !firstDelivery(event.message.idLong)) return
        val message = event.message
        val attachments = message.attachments.map { TextSource.Attachment(it.fileName, it.size.toLong(), it.url) }
            .filterNot { it.isYaml }
        val sources = SourceExtractor.from(message.contentRaw, attachments)
        val missing = message.idLong == thread.idLong && sources.isEmpty() && message.attachments.isEmpty() &&
            needsLog(message.contentRaw)
        runner.submit(thread.idLong, sources, if (missing) REQUEST_LOG else null)
    }

    private fun accepts(thread: ThreadChannel): Boolean =
        thread.parentChannel.idLong in parents && thread.parentChannel.type == ChannelType.FORUM &&
            !thread.isArchived && !thread.isLocked

    @Synchronized
    private fun firstDelivery(id: Long): Boolean {
        if (!recent.add(id)) return false
        if (recent.size > 1024) recent.removeFirst()
        return true
    }

    internal companion object {
        private val failure = Regex(
            """\b(?:(?:plugin|server|game|minecraft) (?:keeps? |has |is )?crash(?:es|ed|ing)|""" +
                """(?:throws?|threw|throwing|getting|got) (?:an? )?\w*exception|failed to (?:load|start|enable)|startup error)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val resolved = Regex(
            """\b(?:resolved|solved|fixed|no longer|stopped crashing|works now|not crashing|doesn't crash|does not crash)\b""",
            RegexOption.IGNORE_CASE,
        )

        fun needsLog(content: String): Boolean =
            failure.containsMatchIn(content) && !resolved.containsMatchIn(content) && !link.containsMatchIn(content)

        val link = Regex("""https?://|mclo\.gs/""", RegexOption.IGNORE_CASE)
        const val REQUEST_LOG = "Please include a sanitized startup log or stack trace. Remove tokens, addresses and personal details first."
    }
}
