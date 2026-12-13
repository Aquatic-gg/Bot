package gg.aquatic.bot.config

import gg.aquatic.bot.staff.Permission

object StaffEnvConfig {
    const val STAFF_ROLE_PERMISSIONS = "STAFF_ROLE_PERMISSIONS"
    const val PANEL_ROLE_PERMISSIONS = "PANEL_ROLE_PERMISSIONS"

    private const val WILDCARD = "*"
    private const val MAX_ROLES = 50

    /** True when either mapping variable is set, readable or not: an unreadable one has already reported its own problem. */
    fun isSet(env: Map<String, String>): Boolean =
        listOf(STAFF_ROLE_PERMISSIONS, PANEL_ROLE_PERMISSIONS).any { env[it]?.trim().orEmpty().isNotEmpty() }

    /**
     * Returns null when neither variable is set. [PANEL_ROLE_PERMISSIONS] is the deprecated name of the same mapping:
     * read when it is the only one set, ignored when both are.
     */
    fun load(
        env: Map<String, String>,
        guildId: Long?,
        problems: MutableList<String>,
        warnings: MutableList<String>,
    ): StaffConfig? {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        val current = value(STAFF_ROLE_PERMISSIONS)
        val deprecated = value(PANEL_ROLE_PERMISSIONS)
        val name: String
        val raw: String
        when {
            current != null -> {
                if (deprecated != null) warnings += "$PANEL_ROLE_PERMISSIONS is ignored because $STAFF_ROLE_PERMISSIONS is set, remove it"
                name = STAFF_ROLE_PERMISSIONS
                raw = current
            }
            deprecated != null -> {
                warnings += "$PANEL_ROLE_PERMISSIONS is deprecated, rename it to $STAFF_ROLE_PERMISSIONS"
                name = PANEL_ROLE_PERMISSIONS
                raw = deprecated
            }
            else -> return null
        }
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
