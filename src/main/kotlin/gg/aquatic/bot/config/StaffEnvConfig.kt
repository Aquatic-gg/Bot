package gg.aquatic.bot.config

import gg.aquatic.bot.staff.Permission

object StaffEnvConfig {
    const val STAFF_ROLE_PERMISSIONS = "STAFF_ROLE_PERMISSIONS"

    private const val WILDCARD = "*"
    private const val MAX_ROLES = 50

    /** True when the mapping variable is set, readable or not: an unreadable one has already reported its own problem. */
    fun isSet(env: Map<String, String>): Boolean = env[STAFF_ROLE_PERMISSIONS]?.trim().orEmpty().isNotEmpty()

    /** Returns null when the variable is not set. */
    fun load(env: Map<String, String>, guildId: Long?, problems: MutableList<String>): StaffConfig? {
        val raw = env[STAFF_ROLE_PERMISSIONS]?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val name = STAFF_ROLE_PERMISSIONS
        val before = problems.size
        val roles = rolePermissions(name, raw, guildId, problems)
        return if (problems.size > before) null else StaffConfig(roles)
    }

    private fun rolePermissions(name: String, raw: String, guildId: Long?, problems: MutableList<String>): Map<Long, Set<Permission>> {
        val entries = raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (entries.isEmpty()) {
            problems += "$name lists no role"
            return emptyMap()
        }
        if (entries.size > MAX_ROLES) {
            problems += "$name must not list more than $MAX_ROLES roles"
            return emptyMap()
        }
        val roles = linkedMapOf<Long, Set<Permission>>()
        entries.forEachIndexed { index, entry ->
            fun problem(text: String) {
                problems += "$name entry ${index + 1} $text"
            }

            val roleRaw = entry.substringBefore(':').trim()
            val role = roleRaw.toLongOrNull()?.takeIf { it > 0 }
            val keys = entry.substringAfter(':', "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            when {
                ':' !in entry || role == null -> problem("must start with a numeric role id followed by ':'")
                role == guildId -> problem("must not use the guild id, that is the @everyone role")
                role in roles -> problem("repeats a role id")
                keys.isEmpty() -> problem("lists no permission")
                else -> {
                    val permissions = permissions(keys)
                    if (permissions == null) problem("lists an unknown permission") else roles[role] = permissions
                }
            }
        }
        return roles
    }

    private fun permissions(keys: List<String>): Set<Permission>? {
        val result = linkedSetOf<Permission>()
        for (key in keys) {
            if (key == WILDCARD) result += Permission.entries else result += Permission.fromKey(key) ?: return null
        }
        return result
    }
}
