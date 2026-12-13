package gg.aquatic.bot.punishment

/** What Discord says about the invoking staff member and the target when a punishment is decided; the one input of [PunishmentService.check] that is not in the request. */
data class PunishStanding(
    val targetIsBot: Boolean,
    val targetInGuild: Boolean,
    val targetIsAdmin: Boolean,
    val targetIsStaff: Boolean,
    val invokerIsAdmin: Boolean,
    val invokerOutranks: Boolean,
    val botOutranks: Boolean,
)
