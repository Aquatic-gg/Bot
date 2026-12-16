package gg.aquatic.bot.verify.review

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.verify.VerifyCustomId
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.PermissionException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData

/**
 * [ReviewChannel] over JDA. No message may mention anyone, whatever the member typed. The channel carries other members'
 * purchase proofs, so it is only fit while `@everyone` cannot view it. [guild] is read per call because the connection is made
 * after the application is composed.
 */
class JdaReviewChannel(
    val channelId: Long,
    private val guild: () -> Guild?,
) : ReviewChannel {
    override suspend fun problems(): List<String> {
        val current = guild() ?: return listOf("the bot is not connected to the guild")
        val channel = current.getTextChannelById(channelId) ?: return listOf("the review channel is not a text channel the bot can see")
        val missing = REQUIRED.filterNot { current.selfMember.hasPermission(channel, it) }.map { "missing ${it.getName()} on the review channel" }
        val open = if (current.publicRole.hasPermission(channel, Permission.VIEW_CHANNEL)) listOf("@everyone can view the review channel") else emptyList()
        return missing + open
    }

    override suspend fun postReview(card: ReviewCard): Long = channel().sendMessage(reviewData(card)).await().idLong

    override suspend fun postFlag(flag: ClaimFlag) {
        channel().sendMessage(flagData(flag)).await()
    }

    override suspend fun postReminder(reviewId: Long) {
        try {
            channel().sendMessage(ReviewText.reminder(reviewId)).setAllowedMentions(emptySet()).await()
        } catch (_: PermissionException) {
            throw ReviewChannelUnavailable("The bot lacks permission to post a reminder")
        } catch (failure: ErrorResponseException) {
            when (failure.errorResponse) {
                ErrorResponse.MISSING_ACCESS, ErrorResponse.MISSING_PERMISSIONS ->
                    throw ReviewChannelUnavailable("Discord refused access to the review channel")
                else -> throw failure
            }
        }
    }

    override suspend fun markDecided(messageId: Long, text: String) {
        channel().editMessageById(messageId, text).setAllowedMentions(emptySet()).setComponents().await()
    }

    private fun channel(): TextChannel {
        val current = guild() ?: throw ReviewChannelUnavailable("The bot is not connected to the guild")
        return current.getTextChannelById(channelId) ?: throw ReviewChannelUnavailable("The review channel is not available")
    }

    internal companion object {
        const val COLOR = 0xD69E2E

        val REQUIRED = listOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)

        fun reviewData(card: ReviewCard): MessageCreateData {
            val embed = EmbedBuilder()
                .setTitle(ReviewText.cardTitle(card.reviewId))
                .setDescription(ReviewText.cardBody(card.userId, card.marketplace, MarkdownSanitizer.escape(card.productName)))
                .addField("Payment", card.paymentRef ?: "none given", true)
                .addField("Proof", ReviewText.proofLine(card.proof), false)
                .setColor(COLOR)
            card.note?.let { embed.addField("Note", MarkdownSanitizer.escape(it), false) }
            return MessageCreateBuilder()
                .setEmbeds(embed.build())
                .setComponents(
                    ActionRow.of(
                        Button.success(VerifyCustomId.approve(card.reviewId), "Approve"),
                        Button.danger(VerifyCustomId.deny(card.reviewId), "Deny"),
                    ),
                )
                .setAllowedMentions(emptySet())
                .build()
        }

        fun flagData(flag: ClaimFlag): MessageCreateData = MessageCreateBuilder()
            .setContent(ReviewText.flag(flag.claimantId, flag.holderId, flag.marketplace, flag.paymentRef))
            .setAllowedMentions(emptySet())
            .build()
    }
}
