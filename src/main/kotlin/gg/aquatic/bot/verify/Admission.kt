package gg.aquatic.bot.verify

import java.time.Duration

/** Whether [AttemptLimiter] lets a member start a lookup now. */
sealed interface Admission {
    data object Admitted : Admission

    /** Too many failed claims within the window; the next one is possible after [wait]. */
    data class LockedOut(val wait: Duration) : Admission

    /** The member looked up a moment ago; try again after [wait]. */
    data class Cooling(val wait: Duration) : Admission

    /** The member's previous lookup is still running. */
    data object Busy : Admission

    /** The limiter tracks as many members as it can, so a new one is refused rather than left unlimited. */
    data object Full : Admission
}
