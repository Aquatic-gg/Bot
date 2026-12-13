package gg.aquatic.bot.api.service

import gg.aquatic.bot.audit.Actor

/** The staff member a signed call acts for, with the Discord roles the permission was decided on. */
data class StaffCaller(val actor: Actor.Staff, val roleIds: Set<Long>)
