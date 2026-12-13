package gg.aquatic.bot.reconcile

import gg.aquatic.bot.license.License
import java.time.Duration

/** Everything the desired roles depend on, read in one transaction. */
class RoleState(
    /** Role of each product, null when it has none; archived products stay in. */
    val products: Map<Long, Long?>,
    val licenses: List<License>,
    grants: List<SubuserGrant> = emptyList(),
    blocks: List<AccessBlock> = emptyList(),
    /** Roles no product has any more that members may still hold; managed until taken from everyone. */
    val retired: Set<Long> = emptySet(),
    /** Grace each product gives an expired license; a product missing from the map gives none. */
    val grace: Map<Long, Duration> = emptyMap(),
    /** The role a product gives the users a license is shared with; a product missing from the map gives them none. */
    val subuserRoles: Map<Long, Long> = emptyMap(),
) {
    private val licensesById: Map<Long, License> = licenses.associateBy { it.id }
    private val blocked: Set<AccessBlock> = blocks.toSet()

    private val sharedLicenses: Map<Long, List<License>> = grants
        .mapNotNull { grant -> licensesById[grant.licenseId]?.let { grant.userId to it } }
        .groupBy({ it.first }, { it.second })

    private val ownLicenses: Map<Long, List<License>> = licenses.groupBy { it.holderDiscordId }

    /** Users who hold a license or share one, whatever its status. */
    val involvedUsers: Set<Long> = ownLicenses.keys + sharedLicenses.keys

    /** Holders of a license of [productId] and the users it is shared with, whatever its status. */
    fun usersOf(productId: Long): Set<Long> = buildSet {
        licenses.filter { it.productId == productId }.mapTo(this) { it.holderDiscordId }
        sharedLicenses.forEach { (userId, shared) -> if (shared.any { it.productId == productId }) add(userId) }
    }

    internal fun licensesOf(userId: Long): List<Pair<License, Boolean>> =
        ownLicenses[userId].orEmpty().map { it to true } + sharedLicenses[userId].orEmpty().map { it to false }

    internal fun isBlocked(userId: Long, productId: Long): Boolean =
        AccessBlock(userId, null) in blocked || AccessBlock(userId, productId) in blocked
}
