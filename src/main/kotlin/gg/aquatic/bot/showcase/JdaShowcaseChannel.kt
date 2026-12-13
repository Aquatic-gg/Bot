package gg.aquatic.bot.showcase

import dev.minn.jda.ktx.coroutines.await
import kotlinx.coroutines.future.await as awaitFuture
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData

/**
 * [ShowcaseChannel] over JDA. Every request is awaited, never completed, so no thread blocks on Discord, and [guild] is
 * read per call because the connection is made after the application is composed. Messages are sent with notifications
 * suppressed and with every mention type switched off, so a showcase message never pings anyone, and an edit replaces
 * the whole message (embed and buttons) while allowing no mentions either.
 */
class JdaShowcaseChannel(
    override val channelId: Long,
    private val guild: () -> Guild?,
) : ShowcaseChannel {
    override suspend fun problems(): List<String> {
        val current = guild() ?: return listOf("the bot is not connected to the guild")
        val channel = current.getTextChannelById(channelId) ?: return listOf("the showcase channel $channelId is not a text channel the bot can see")
        return REQUIRED.filterNot { current.selfMember.hasPermission(channel, it) }.map { "missing ${it.getName()} on the showcase channel" }
    }

    override suspend fun ownMessages(max: Int): OwnMessages {
        val current = requireGuild()
        val newestFirst = textChannel(current).iterableHistory.takeAsync(max).awaitFuture()
        val self = current.jda.selfUser.idLong
        val own = newestFirst
            .filter { it.author.idLong == self }
            .map { message -> OwnMessage(message.idLong, message.embeds.any { it.footer?.text == ShowcaseCard.MARKER }) }
        return OwnMessages(own, truncated = newestFirst.size >= max)
    }

    override suspend fun send(card: ShowcaseCard): Long =
        textChannel(requireGuild()).sendMessage(createData(card)).await().idLong

    override suspend fun edit(messageId: Long, card: ShowcaseCard): EditResult = try {
        textChannel(requireGuild()).editMessageById(messageId, editData(card)).await()
        EditResult.Edited
    } catch (failure: ErrorResponseException) {
        if (isMissing(failure)) EditResult.Missing else throw failure
    }

    override suspend fun delete(messageId: Long) {
        try {
            textChannel(requireGuild()).deleteMessageById(messageId).await()
        } catch (failure: ErrorResponseException) {
            if (!isMissing(failure)) throw failure
        }
    }

    private fun textChannel(current: Guild): TextChannel =
        current.getTextChannelById(channelId) ?: throw IllegalStateException("The showcase channel $channelId is not available")

    private fun requireGuild(): Guild = guild() ?: throw IllegalStateException("The bot is not connected to the guild")

    internal companion object {
        const val COLOR = 0x2B6CB0

        val REQUIRED = listOf(
            Permission.VIEW_CHANNEL,
            Permission.MESSAGE_SEND,
            Permission.MESSAGE_EMBED_LINKS,
            Permission.MESSAGE_HISTORY,
        )

        fun createData(card: ShowcaseCard): MessageCreateData {
            val embed = EmbedBuilder().setTitle(card.title).setColor(COLOR).setFooter(card.footer)
            card.fields.forEach { embed.addField(it.name, MarkdownSanitizer.escape(it.value), it.inline) }
            val builder = MessageCreateBuilder()
                .setEmbeds(embed.build())
                .setAllowedMentions(emptySet())
                .setSuppressedNotifications(true)
            val buttons = card.buttons.map { Button.link(it.url, it.label) } + listOfNotNull(card.action?.let { Button.primary(it.customId, it.label) })
            if (buttons.isNotEmpty()) builder.setComponents(ActionRow.of(buttons))
            return builder.build()
        }

        /** Replaces the embed and the buttons as a whole, so a button that left the card also leaves the message. */
        fun editData(card: ShowcaseCard): MessageEditData = MessageEditData.fromCreateData(createData(card))

        fun isMissing(failure: ErrorResponseException): Boolean = failure.errorResponse == ErrorResponse.UNKNOWN_MESSAGE
    }
}
