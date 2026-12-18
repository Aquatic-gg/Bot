package gg.aquatic.bot.lookup

import gg.aquatic.bot.subuser.SubuserStatus
import java.time.Instant

/** An open subuser grant in the staff list; [holderId] is null once the license holder was erased. */
data class SubuserRow(
    val grantId: Long,
    val licenseId: Long,
    val product: UserProfile.ProductRef,
    val holderId: Long?,
    val granteeId: Long,
    val status: SubuserStatus,
    val since: Instant,
)
