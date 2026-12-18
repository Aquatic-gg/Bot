package gg.aquatic.bot.license

import java.time.Instant

/** The last row of the previous page; the next page starts after it in the same [LicenseSort]. */
sealed interface LicenseCursor {
    data class Newest(val id: Long) : LicenseCursor

    /** A null [expiresAt] is a license that never expires, which sorts after every dated one. */
    data class Expiry(val expiresAt: Instant?, val id: Long) : LicenseCursor
}
