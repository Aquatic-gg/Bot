package gg.aquatic.bot.license

import java.time.Instant

/**
 * What a license is worth to staff right now. The first matching rule wins: revoked and refunded by status, then the
 * staff suspension, then the passed expiry. Expiry ignores the product's grace, which is a granting rule.
 */
enum class LicenseState {
    ACTIVE,
    SUSPENDED,
    EXPIRED,
    REVOKED,
    REFUNDED,
    ;

    companion object {
        fun of(status: LicenseStatus, staffSuspended: Boolean, expiresAt: Instant?, now: Instant): LicenseState = when {
            status == LicenseStatus.REVOKED -> REVOKED
            status == LicenseStatus.REFUNDED -> REFUNDED
            staffSuspended -> SUSPENDED
            expiresAt != null && !expiresAt.isAfter(now) -> EXPIRED
            else -> ACTIVE
        }

        fun of(license: License, now: Instant): LicenseState = of(license.status, license.staffSuspended, license.expiresAt, now)
    }
}
