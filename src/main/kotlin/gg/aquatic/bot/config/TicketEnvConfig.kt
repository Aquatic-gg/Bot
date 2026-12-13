package gg.aquatic.bot.config

object TicketEnvConfig {
    const val TICKET_CHANNEL_ID = "TICKET_CHANNEL_ID"
    const val TICKET_SUPPORT_ROLE_ID = "TICKET_SUPPORT_ROLE_ID"
    const val TICKET_MAX_OPEN = "TICKET_MAX_OPEN"
    const val TICKET_INACTIVITY_WARN_HOURS = "TICKET_INACTIVITY_WARN_HOURS"
    const val TICKET_INACTIVITY_CLOSE_HOURS = "TICKET_INACTIVITY_CLOSE_HOURS"
    const val TICKET_TRANSCRIPT_RETENTION_DAYS = "TICKET_TRANSCRIPT_RETENTION_DAYS"

    /** A private thread archives after a week without a message, so warning plus closing has to fit before that. */
    const val MAX_IDLE_HOURS = 168

    private val GROUP = listOf(TICKET_CHANNEL_ID, TICKET_SUPPORT_ROLE_ID)
    private val OPTIONAL = listOf(
        TICKET_MAX_OPEN,
        TICKET_INACTIVITY_WARN_HOURS,
        TICKET_INACTIVITY_CLOSE_HOURS,
        TICKET_TRANSCRIPT_RETENTION_DAYS,
    )
    private val MAX_OPEN = 1..10
    private val WARN_HOURS = 1..120
    private val CLOSE_HOURS = 1..72
    private val RETENTION_DAYS = 30..3650

    /** Returns null when no ticket variable is set; a partly set group adds a problem per missing name. */
    fun load(env: Map<String, String>, problems: MutableList<String>): TicketConfig? {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        if ((GROUP + OPTIONAL).all { value(it) == null }) return null
        val missing = GROUP.filter { value(it) == null }
        if (missing.isNotEmpty()) {
            missing.forEach { problems += "$it is required when tickets are configured" }
            return null
        }

        val before = problems.size

        fun id(name: String): Long? =
            value(name)?.toLongOrNull()?.takeIf { it > 0 }
                .also { if (it == null) problems += "$name must be a positive whole number" }

        fun number(name: String, range: IntRange): Int? {
            val raw = value(name) ?: return null
            val parsed = raw.toIntOrNull()?.takeIf { it in range }
            if (parsed == null) problems += "$name must be a whole number from ${range.first} to ${range.last}"
            return parsed
        }

        val channel = id(TICKET_CHANNEL_ID)
        val role = id(TICKET_SUPPORT_ROLE_ID)
        val maxOpen = number(TICKET_MAX_OPEN, MAX_OPEN) ?: TicketConfig.DEFAULT_MAX_OPEN
        val warn = number(TICKET_INACTIVITY_WARN_HOURS, WARN_HOURS) ?: TicketConfig.DEFAULT_WARN_HOURS
        val close = number(TICKET_INACTIVITY_CLOSE_HOURS, CLOSE_HOURS) ?: TicketConfig.DEFAULT_CLOSE_HOURS
        val retention = number(TICKET_TRANSCRIPT_RETENTION_DAYS, RETENTION_DAYS)
        if (problems.size == before && warn + close >= MAX_IDLE_HOURS) {
            problems += "$TICKET_INACTIVITY_WARN_HOURS plus $TICKET_INACTIVITY_CLOSE_HOURS must be less than $MAX_IDLE_HOURS"
        }

        if (problems.size > before || channel == null || role == null) return null
        return TicketConfig(channel, role, maxOpen, warn, close, retention)
    }
}
