package gg.aquatic.bot.license

import gg.aquatic.bot.product.Change

/** The fields of an [AccessPolicy] a staff command changes; a null number is left alone. */
data class AccessPolicyPatch(
    val graceHours: Int? = null,
    val subuserRoleId: Change<Long> = Change.Keep,
    val subuserLimit: Int? = null,
    val swapLimit: Int? = null,
    val swapWindowDays: Int? = null,
) {
    /** The first value outside the bounds of [AccessPolicy], named for staff, or null when all are within them. */
    fun problem(): String? = when {
        graceHours != null && graceHours !in AccessPolicy.GRACE_HOURS -> "Grace must be ${AccessPolicy.GRACE_HOURS.first} to ${AccessPolicy.GRACE_HOURS.last} hours."
        subuserLimit != null && subuserLimit !in AccessPolicy.SUBUSER_LIMIT -> "The subuser limit must be ${AccessPolicy.SUBUSER_LIMIT.first} to ${AccessPolicy.SUBUSER_LIMIT.last}."
        swapLimit != null && swapLimit !in AccessPolicy.SWAP_LIMIT -> "The swap limit must be ${AccessPolicy.SWAP_LIMIT.first} to ${AccessPolicy.SWAP_LIMIT.last}."
        swapWindowDays != null && swapWindowDays !in AccessPolicy.SWAP_WINDOW_DAYS -> "The swap window must be ${AccessPolicy.SWAP_WINDOW_DAYS.first} to ${AccessPolicy.SWAP_WINDOW_DAYS.last} days."
        else -> null
    }

    val isEmpty: Boolean
        get() = graceHours == null && subuserRoleId == Change.Keep && subuserLimit == null && swapLimit == null && swapWindowDays == null

    /** [policy] with the patched fields; call [problem] first, an out-of-bounds value is refused by [AccessPolicy]. */
    fun applyTo(policy: AccessPolicy): AccessPolicy = policy.copy(
        graceHours = graceHours ?: policy.graceHours,
        subuserRoleId = when (val role = subuserRoleId) {
            Change.Keep -> policy.subuserRoleId
            is Change.To -> role.value
        },
        subuserLimit = subuserLimit ?: policy.subuserLimit,
        swapLimit = swapLimit ?: policy.swapLimit,
        swapWindowDays = swapWindowDays ?: policy.swapWindowDays,
    )
}
