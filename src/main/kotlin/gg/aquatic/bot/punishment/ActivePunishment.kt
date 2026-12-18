package gg.aquatic.bot.punishment

/** An active punishment as a staff list shows it; [erasedSubject] is set once the member was erased, and [memberId] then is null. */
data class ActivePunishment(val punishment: Punishment, val erasedSubject: Long?) {
    val memberId: Long? get() = if (erasedSubject == null) punishment.userId else null
}
