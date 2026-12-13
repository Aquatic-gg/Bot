package gg.aquatic.bot.punishment

/** Why a punishment is not imposed, in the order [PunishmentService.check] decides. */
enum class PunishRefusal {
    BOT,
    SELF,
    ADMINISTRATOR,
    STAFF_NEEDS_ADMIN,
    MUTE_NEEDS_DURATION,
    MUTE_TOO_LONG,
    MUTE_NOT_IN_GUILD,
    MUTE_INVOKER_RANK,
    MUTE_BOT_RANK,
}
