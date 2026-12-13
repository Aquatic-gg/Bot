package gg.aquatic.bot.lookup

import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.TicketPriority
import gg.aquatic.bot.ticket.TicketStatus
import java.time.Instant

/**
 * What staff see of one member: licenses, subuser grants both ways, active punishments and the newest tickets. It holds
 * nothing the staff commands do not show: no ticket log link, versions, ratings, payment references or e-mail.
 */
data class UserProfile(
    val userId: Long,
    val licenses: List<Held>,
    val shared: List<Grant>,
    val received: List<Grant>,
    val punishments: List<Punished>,
    val tickets: List<Opened>,
) {
    data class ProductRef(val id: Long, val slug: String, val name: String)

    /** [granting] is whether the license gives access now, grace included. */
    data class Held(
        val licenseId: Long,
        val product: ProductRef,
        val source: LicenseSource,
        val status: LicenseStatus,
        val staffSuspended: Boolean,
        val expiresAt: Instant?,
        val granting: Boolean,
    )

    /** A grant or live invitation on license [licenseId]; [memberId] is the other side: the subuser in [shared], the holder in [received]. */
    data class Grant(
        val licenseId: Long,
        val product: ProductRef,
        val memberId: Long,
        val status: SubuserStatus,
        val since: Instant,
    )

    /** [product] is null for a punishment that covers every product. */
    data class Punished(
        val id: Long,
        val type: PunishmentType,
        val product: ProductRef?,
        val createdAt: Instant,
        val expiresAt: Instant?,
    )

    data class Opened(
        val id: Long,
        val product: ProductRef,
        val status: TicketStatus,
        val priority: TicketPriority,
        val openedAt: Instant,
        val closedAt: Instant?,
        val threadId: Long?,
    )
}
