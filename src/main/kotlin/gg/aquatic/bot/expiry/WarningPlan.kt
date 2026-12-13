package gg.aquatic.bot.expiry

import java.time.Instant

/**
 * What to do with the warnings of one license at one moment: [send] the most urgent due warning nobody has claimed, and
 * record every longer one still open as [superseded] (claimed, never sent), so a bot that was down past a threshold
 * sends one message and not a stale one after it.
 */
data class WarningPlan(val send: NoticeKind?, val superseded: List<NoticeKind>) {
    companion object {
        val None = WarningPlan(null, emptyList())

        /** [claimed] are the warnings already claimed for this very [expiresAt]. */
        fun of(expiresAt: Instant, now: Instant, claimed: Set<NoticeKind>): WarningPlan {
            if (!now.isBefore(expiresAt)) return None
            val due = NoticeKind.WARNINGS.filter { kind -> !expiresAt.minus(checkNotNull(kind.lead)).isAfter(now) }
            val open = due.filter { it !in claimed }
            val urgent = due.lastOrNull() ?: return None
            if (open.isEmpty()) return None
            val send = urgent.takeIf { it !in claimed }
            return WarningPlan(send, open - listOfNotNull(send).toSet())
        }
    }
}
