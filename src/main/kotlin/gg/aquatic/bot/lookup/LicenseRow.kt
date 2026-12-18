package gg.aquatic.bot.lookup

import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.license.LicenseStatus
import java.time.Instant

/** A license in the staff list; [holderId] is null once the holder was erased. */
data class LicenseRow(
    val licenseId: Long,
    val holderId: Long?,
    val product: UserProfile.ProductRef,
    val source: LicenseSource,
    val status: LicenseStatus,
    val state: LicenseState,
    val staffSuspended: Boolean,
    val expiresAt: Instant?,
    val openSubusers: Long,
)
