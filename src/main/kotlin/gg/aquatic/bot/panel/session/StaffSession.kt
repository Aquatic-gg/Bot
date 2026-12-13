package gg.aquatic.bot.panel.session

import gg.aquatic.bot.panel.auth.Permission
import java.time.Instant

/** [handle] identifies the session in listings and revoke links; it is unrelated to the cookie value. */
data class StaffSession(
    val handle: String,
    val userId: Long,
    val roleIds: Set<Long>,
    val permissions: Set<Permission>,
    val csrfToken: String,
    val createdAt: Instant,
    val lastSeenAt: Instant,
    val rolesCheckedAt: Instant,
) {
    override fun toString(): String = "StaffSession(handle=$handle, userId=$userId, createdAt=$createdAt)"
}
