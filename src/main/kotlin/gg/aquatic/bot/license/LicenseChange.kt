package gg.aquatic.bot.license

/** What a license write did. [Unchanged] and [Missing] record no audit entry and trigger no reconcile. */
sealed interface LicenseChange {
    data class Changed(val license: License) : LicenseChange

    /** The license already had the value asked for. */
    data class Unchanged(val license: License) : LicenseChange

    data object Missing : LicenseChange
}
