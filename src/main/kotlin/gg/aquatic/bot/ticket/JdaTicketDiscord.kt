package gg.aquatic.bot.ticket

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.support.HintMessage
import kotlinx.coroutines.future.await as awaitFuture
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.FileUpload
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.Procedure
import org.slf4j.LoggerFactory

/**
 * [TicketDiscord] over JDA. Every request is awaited, never completed, so no thread blocks on Discord. [guild] is read
 * per call because the connection is made after the application is composed.
 *
 * JDA 6.7.0 has no request for one thread by id: a thread is found in the cache, then among the guild's active
 * threads, then among the archived private threads of the ticket channel.
 */
class JdaTicketDiscord(
    private val channelId: Long,
    private val guild: () -> Guild?,
) : TicketDiscord {
    private val logger = LoggerFactory.getLogger(JdaTicketDiscord::class.java)

    override suspend fun channelProblems(): List<String> {
        val current = guild() ?: return listOf("the bot is not connected to the guild")
        val channel = current.getTextChannelById(channelId) ?: return listOf("the ticket channel $channelId is not a text channel the bot can see")
        val missing = REQUIRED.filterNot { current.selfMember.hasPermission(channel, it) }
        return missing.map { "missing ${it.getName()} on the ticket channel" }
    }

    override suspend fun createThread(name: String, openerId: Long): ThreadCreation {
        val channel = ticketChannel()
        val thread = channel.createThreadChannel(name.take(MAX_THREAD_NAME), true)
            .setInvitable(false)
            .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_1_WEEK)
            .await()
        val added = try {
            thread.addThreadMemberById(openerId).await()
            true
        } catch (failure: ErrorResponseException) {
            logger.warn("Could not add the opener to a ticket thread ({})", failure.errorResponse)
            false
        }
        return ThreadCreation(thread.idLong, added)
    }

    override suspend fun postPanel(text: String) {
        ticketChannel().sendMessage(text)
            .setComponents(ActionRow.of(Button.primary(TicketCustomId.open(), "Open a ticket")))
            .setAllowedMentions(emptyList())
            .await()
    }

    override suspend fun postOpening(threadId: Long, message: OpeningMessage) {
        val thread = requireThread(threadId)
        val embed = EmbedBuilder()
            .setTitle("Ticket #${message.ticketId}")
            .addField("Opened by", "<@${message.openerId}>", true)
            .addField("Product", escape(message.productName), true)
            .addField("Priority", if (message.priority == TicketPriority.BUYER) "P1 - license holder" else "P2", true)
            .addField("Minecraft", escape(message.mcVersion), true)
            .addField("Server software", escape(message.serverSoftware), true)
            .addField("Plugin version", escape(message.pluginVersion), true)
        message.logLink?.let { embed.addField("Log", escape(it), false) }
        if (message.licenseInactive) embed.addField("License", "The opener has a license of this product that is not active.", false)
        thread.sendMessage("<@&${message.supportRoleId}>")
            .setEmbeds(embed.build())
            .setComponents(
                ActionRow.of(
                    Button.success(TicketCustomId.claim(message.ticketId), "Claim"),
                    Button.danger(TicketCustomId.close(message.ticketId), "Close"),
                ),
            )
            .setAllowedMentions(listOf(Message.MentionType.ROLE))
            .mentionRoles(message.supportRoleId)
            .await()
    }

    override suspend fun hint(threadId: Long, text: String) {
        HintMessage.send(requireThread(threadId), text)
    }

    override suspend fun post(threadId: Long, text: String, pingUserId: Long?) {
        val action = requireThread(threadId).sendMessage(text)
        if (pingUserId == null) {
            action.setAllowedMentions(emptyList())
        } else {
            action.setAllowedMentions(listOf(Message.MentionType.USER)).mentionUsers(pingUserId)
        }
        action.await()
    }

    override suspend fun history(threadId: Long, max: Int): ThreadHistory {
        val newestFirst = requireThread(threadId).iterableHistory.takeAsync(max + 1).awaitFuture()
        val kept = newestFirst.take(max).asReversed()
        val lines = kept.map { message ->
            TranscriptLine(
                at = message.timeCreated.toInstant(),
                author = message.member?.effectiveName ?: message.author.effectiveName,
                content = transcriptText(message),
                attachmentUrls = message.attachments.map { it.url },
                authorId = message.author.idLong,
            )
        }
        return ThreadHistory(lines, truncated = newestFirst.size > max)
    }

    override suspend fun dm(userId: Long, message: DmMessage): DmResult = try {
        val channel = requireGuild().jda.openPrivateChannelById(userId).await()
        val action = channel.sendMessage(message.text).setAllowedMentions(emptyList())
        if (message.fileName != null && message.fileBytes != null) {
            action.addFiles(FileUpload.fromData(message.fileBytes, message.fileName))
        }
        message.ratingTicketId?.let { id ->
            action.setComponents(ActionRow.of((MIN_RATING..MAX_RATING).map { Button.secondary(TicketCustomId.rate(id, it), it.toString()) }))
        }
        action.await()
        DmResult.Delivered
    } catch (failure: ErrorResponseException) {
        when (failure.errorResponse) {
            ErrorResponse.CANNOT_SEND_TO_USER -> DmResult.Closed
            ErrorResponse.UNKNOWN_USER -> DmResult.UnknownUser
            else -> throw failure
        }
    }

    override suspend fun lockAndArchive(threadId: Long) {
        findThread(threadId)?.manager?.setLocked(true)?.setArchived(true)?.await()
    }

    override suspend fun exists(threadId: Long): Boolean = findThread(threadId) != null

    private suspend fun findThread(threadId: Long): ThreadChannel? {
        val current = requireGuild()
        current.getThreadChannelById(threadId)?.let { return it }
        current.retrieveActiveThreads().await().firstOrNull { it.idLong == threadId }?.let { return it }
        var found: ThreadChannel? = null
        var seen = 0
        ticketChannel().retrieveArchivedPrivateThreadChannels().forEachAsync(
            Procedure<ThreadChannel> { thread ->
                if (thread.idLong == threadId) found = thread
                seen++
                found == null && seen < MAX_ARCHIVE_SCAN
            },
        ).awaitFuture()
        return found
    }

    private suspend fun requireThread(threadId: Long): ThreadChannel =
        findThread(threadId) ?: throw IllegalStateException("Ticket thread $threadId does not exist")

    private fun ticketChannel(): TextChannel =
        requireGuild().getTextChannelById(channelId) ?: throw IllegalStateException("The ticket channel $channelId is not available")

    private fun requireGuild(): Guild = guild() ?: throw IllegalStateException("The bot is not connected to the guild")

    private fun escape(text: String): String = MarkdownSanitizer.escape(text)

    internal companion object {
        fun transcriptText(message: Message): String {
            val raw = message.contentRaw
            if (raw.isNotEmpty() || message.author.idLong != message.jda.selfUser.idLong) return raw
            // HintMessage sends one top-level display. Other component layouts can contain controls.
            val display = message.components.singleOrNull() as? TextDisplay ?: return raw
            return display.content.take(2_000)
        }

        const val MAX_THREAD_NAME = 100
        const val MAX_ARCHIVE_SCAN = 2000
        const val MIN_RATING = 1
        const val MAX_RATING = 5
        val REQUIRED = listOf(
            Permission.VIEW_CHANNEL,
            Permission.CREATE_PRIVATE_THREADS,
            Permission.MESSAGE_SEND_IN_THREADS,
            Permission.MESSAGE_HISTORY,
            Permission.MANAGE_THREADS,
        )
    }
}
