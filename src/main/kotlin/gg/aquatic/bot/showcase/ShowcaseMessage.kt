package gg.aquatic.bot.showcase

import java.time.Instant

/** The message that currently shows [slot] and the hash of the card it was last written with. */
data class ShowcaseMessage(
    val slot: String,
    val channelId: Long,
    val messageId: Long,
    val contentHash: String,
    val updatedAt: Instant,
)
