package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor

/** The reason and issuer a punishment was created with, from its `punishment.create` audit entry; [actor] is null once the staff member was erased. */
data class PunishmentIssue(val reason: String, val actor: Actor?)
