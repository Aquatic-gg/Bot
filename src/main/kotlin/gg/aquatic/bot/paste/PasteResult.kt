package gg.aquatic.bot.paste

internal sealed interface PasteResult {
    data class Published(val key: String) : PasteResult
    data object Rejected : PasteResult
    data object RateLimited : PasteResult
    data object Unconfirmed : PasteResult
}
