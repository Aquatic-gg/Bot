package gg.aquatic.bot.subuser

import java.time.Instant

/** An open grant with the license facts a staff list shows; [holderDiscordId] is null once the license holder was erased. */
data class ListedGrant(
    val grant: StoredGrant,
    val productId: Long,
    val holderDiscordId: Long?,
) {
    val invitedAt: Instant get() = grant.invitedAt
}
