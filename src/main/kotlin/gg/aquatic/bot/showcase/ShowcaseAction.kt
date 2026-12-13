package gg.aquatic.bot.showcase

/** A button under a showcase message that is answered by the bot, not opened as a link; [customId] is routed by the button registry. */
data class ShowcaseAction(val label: String, val customId: String)
