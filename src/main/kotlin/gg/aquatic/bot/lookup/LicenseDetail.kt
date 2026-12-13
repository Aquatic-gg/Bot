package gg.aquatic.bot.lookup

/** One license with its holder and the subuser grants open on it; [grants] carry the subuser as `memberId`. */
data class LicenseDetail(
    val holderId: Long,
    val license: UserProfile.Held,
    val grants: List<UserProfile.Grant>,
)
