package gg.aquatic.bot.license

import java.time.Duration

/**
 * How a product treats an expired license and a shared one. The defaults are what a product without a stored policy
 * gets: no grace, no subusers. The bounds are the ones the database enforces.
 */
data class AccessPolicy(
    val graceHours: Int = 0,
    val subuserRoleId: Long? = null,
    val subuserLimit: Int = 0,
    val swapLimit: Int = 3,
    val swapWindowDays: Int = 30,
) {
    init {
        require(graceHours in GRACE_HOURS) { "Grace must be within $GRACE_HOURS hours: $graceHours" }
        require(subuserLimit in SUBUSER_LIMIT) { "Subuser limit must be within $SUBUSER_LIMIT: $subuserLimit" }
        require(swapLimit in SWAP_LIMIT) { "Swap limit must be within $SWAP_LIMIT: $swapLimit" }
        require(swapWindowDays in SWAP_WINDOW_DAYS) { "Swap window must be within $SWAP_WINDOW_DAYS days: $swapWindowDays" }
    }

    val grace: Duration get() = Duration.ofHours(graceHours.toLong())

    val swapWindow: Duration get() = Duration.ofDays(swapWindowDays.toLong())

    companion object {
        val GRACE_HOURS = 0..720
        val SUBUSER_LIMIT = 0..10
        val SWAP_LIMIT = 0..50
        val SWAP_WINDOW_DAYS = 1..365
    }
}
