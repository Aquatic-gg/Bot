package gg.aquatic.bot.subuser

import java.time.Instant

/** What a member shares with others and what others share with them; open grants and live invitations only. */
data class SubuserOverview(val shared: List<Shared>, val received: List<Received>) {
    data class Shared(val product: String, val subuserId: Long, val status: SubuserStatus, val since: Instant)

    data class Received(val product: String, val holderId: Long, val status: SubuserStatus, val since: Instant)
}
