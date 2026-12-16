package gg.aquatic.bot.ticket

import gg.aquatic.bot.analysis.AnalysisInput

internal class TicketAnalysis(
    private val store: TicketStore,
    private val discord: TicketDiscord,
    private val check: suspend (String, String, String?, AnalysisInput) -> String,
) {
    suspend fun validate(threadId: Long, input: AnalysisInput): String {
        val (slug, version) = store.configTarget(threadId) ?: return "This product is no longer available."
        return check(slug, version, input.name, input)
    }

    suspend fun post(threadId: Long, text: String) {
        // A staff member can close the ticket while a download is in flight.
        if (store.byThread(threadId)?.status == TicketStatus.OPEN) discord.post(threadId, text)
    }
}
