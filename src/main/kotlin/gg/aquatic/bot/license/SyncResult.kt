package gg.aquatic.bot.license

/** The outcome of [LicenseSync.apply]. */
enum class SyncResult {
    /** The report changed the license. */
    Applied,

    /** The license already matched the report. */
    NoChange,

    /** Staff suspended or revoked the license, so reports cannot change it. */
    Locked,

    Missing,
}
