package gg.aquatic.bot.reviewfeed.channel

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.reviewfeed.ReviewFeedCard
import gg.aquatic.bot.text.LineCut
import kotlinx.coroutines.future.await as awaitFuture
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData

/**
 * [ReviewFeedChannel] over JDA. Every request is awaited, never completed, and [guild] is read per call because the
 * connection is made after the application is composed. Review text is escaped as plain text and messages are sent
 * with notifications suppressed and every mention type switched off, so a review never pings anyone or renders a
 * masked link; an edit replaces the whole message and allows no mentions either.
 */
class JdaReviewFeedChannel(
    override val channelId: Long,
    private val guild: () -> Guild?,
) : ReviewFeedChannel {
    override suspend fun problems(): List<String> {
        val current = guild() ?: return listOf("the bot is not connected to the guild")
        val channel = current.getTextChannelById(channelId) ?: return listOf("the review feed channel $channelId is not a text channel the bot can see")
        return REQUIRED.filterNot { current.selfMember.hasPermission(channel, it) }.map { "missing ${it.getName()} on the review feed channel" }
    }

    override suspend fun recent(max: Int): List<FeedMessage> {
        val current = requireGuild()
        val newestFirst = textChannel(current).iterableHistory.takeAsync(max).awaitFuture()
        val self = current.jda.selfUser.idLong
        return newestFirst
            .filter { it.author.idLong == self }
            .map { message -> FeedMessage(message.idLong, message.embeds.firstNotNullOfOrNull { it.footer?.text }) }
    }

    override suspend fun send(card: ReviewFeedCard): Long =
        textChannel(requireGuild()).sendMessage(createData(card)).await().idLong

    override suspend fun edit(messageId: Long, card: ReviewFeedCard): FeedEdit = try {
        textChannel(requireGuild()).editMessageById(messageId, editData(card)).await()
        FeedEdit.Edited
    } catch (failure: ErrorResponseException) {
        if (isMissing(failure)) FeedEdit.Missing else throw failure
    }

    override suspend fun delete(messageId: Long): Boolean = try {
        textChannel(requireGuild()).deleteMessageById(messageId).await()
        true
    } catch (failure: ErrorResponseException) {
        if (isMissing(failure)) false else throw failure
    }

    private fun textChannel(current: Guild): TextChannel =
        current.getTextChannelById(channelId) ?: throw IllegalStateException("The review feed channel $channelId is not available")

    private fun requireGuild(): Guild = guild() ?: throw IllegalStateException("The bot is not connected to the guild")

    internal companion object {
        const val COLOR = 0xF2B01E
        const val BADGE_NAME = "Reviewer"
        const val BADGE_VALUE = "Verified buyer"
        const val LINK_LABEL = "View product"

        val REQUIRED = listOf(
            Permission.VIEW_CHANNEL,
            Permission.MESSAGE_SEND,
            Permission.MESSAGE_EMBED_LINKS,
            Permission.MESSAGE_HISTORY,
        )

        fun createData(card: ReviewFeedCard): MessageCreateData {
            val embed = EmbedBuilder()
                .setTitle(card.title)
                .setDescription(LineCut.cut(escape(card.description), MessageEmbed.DESCRIPTION_MAX_LENGTH))
                .setColor(COLOR)
                .setFooter(card.footer)
            if (card.verifiedBuyer) embed.addField(BADGE_NAME, BADGE_VALUE, false)
            val builder = MessageCreateBuilder()
                .setEmbeds(embed.build())
                .setAllowedMentions(emptySet())
                .setSuppressedNotifications(true)
            card.linkUrl?.let { builder.setComponents(ActionRow.of(Button.link(it, LINK_LABEL))) }
            return builder.build()
        }

        /** JDA's escape leaves brackets alone, and `[text](url)` would show a link whose target the reader cannot see. */
        private fun escape(text: String): String = MarkdownSanitizer.escape(text).replace("[", "\\[").replace("]", "\\]")

        /** Replaces the embed and the button as a whole, so a badge or link that left the card also leaves the message. */
        fun editData(card: ReviewFeedCard): MessageEditData = MessageEditData.fromCreateData(createData(card))

        fun isMissing(failure: ErrorResponseException): Boolean = failure.errorResponse == ErrorResponse.UNKNOWN_MESSAGE
    }
}
