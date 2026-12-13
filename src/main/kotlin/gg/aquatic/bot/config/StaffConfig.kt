package gg.aquatic.bot.config

import gg.aquatic.bot.staff.Permission

data class StaffConfig(val rolePermissions: Map<Long, Set<Permission>>)
