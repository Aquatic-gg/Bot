package gg.aquatic.bot.subuser

import java.time.Instant

/** One row of the subuser grants: an invitation or a grant of [subuserId] on license [licenseId]. */
data class StoredGrant(
    val id: Long,
    val licenseId: Long,
    val subuserId: Long,
    val status: SubuserStatus,
    val invitedAt: Instant,
    val acceptedAt: Instant?,
)
