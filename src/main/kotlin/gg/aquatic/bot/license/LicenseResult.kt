package gg.aquatic.bot.license

import java.time.Instant

/** The outcome of a staff license action; only the first three recorded audit entries. */
sealed interface LicenseResult {
    data class Granted(val license: License) : LicenseResult

    /** [licenses] licenses were revoked and [subusersEnded] subusers lost access with them. */
    data class Revoked(val licenses: Int, val subusersEnded: Int) : LicenseResult

    data class Extended(val licenseId: Long, val expiresAt: Instant) : LicenseResult

    data object UnknownProduct : LicenseResult

    /** The holder already has a license of the product that gives access. */
    data object AlreadyGranting : LicenseResult

    /** Nothing of the holder's for this product is left to revoke. */
    data object NothingToRevoke : LicenseResult

    /** The holder has no license of the product that is active and not suspended. */
    data object NoLicense : LicenseResult

    /** The license never expires, so there is nothing to extend. */
    data object NoExpiry : LicenseResult

    /** Staff may not grant or extend their own license. */
    data object SelfAction : LicenseResult
}
