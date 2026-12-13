package gg.aquatic.bot.subuser

/** What a staff removal of a subuser came to. */
sealed interface StaffRemoveResult {
    /** [hadAccess] is false for an invitation withdrawn before it was accepted. */
    data class Removed(val hadAccess: Boolean) : StaffRemoveResult

    data object NotSubuser : StaffRemoveResult

    /** The acting staff member is the license holder; staff do not change their own licenses. */
    data object OwnLicense : StaffRemoveResult
}
