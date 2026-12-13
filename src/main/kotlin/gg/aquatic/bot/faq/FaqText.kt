package gg.aquatic.bot.faq

import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData

/** The message that posts an FAQ answer; it can never mention anyone. */
object FaqText {
    fun answer(entry: FaqEntry): MessageCreateData = MessageCreateBuilder()
        .setContent("**${MarkdownSanitizer.escape(entry.question)}**\n${entry.answer}")
        .setAllowedMentions(emptySet())
        .build()
}
