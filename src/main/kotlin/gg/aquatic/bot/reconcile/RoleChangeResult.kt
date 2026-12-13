package gg.aquatic.bot.reconcile

/** What Discord answered to one role change; a refusal is a value for the reconciler to log, never an exception. */
sealed interface RoleChangeResult {
    data object Applied : RoleChangeResult

    /** The user is no longer in the guild. */
    data object NotMember : RoleChangeResult

    /** The bot lacks the permission, or the role sits above the bot's own role. */
    data class Denied(val detail: String) : RoleChangeResult

    /** Any other failure, such as a role that no longer exists or a server error. */
    data class Failed(val detail: String) : RoleChangeResult
}
