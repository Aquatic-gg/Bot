package gg.aquatic.bot.assets.download

import gg.aquatic.bot.product.Marketplace
import java.net.URI
import java.time.Instant

/** The outcome of a download request; a [Link] is for the one member who asked and is never logged. */
sealed interface DownloadResult {
    /** The asset does not exist or the member may not see it. */
    data object Refused : DownloadResult

    /** Listed for the member but not unlocked yet; the unlocking review goes to [marketplace]. */
    data class Locked(val marketplace: Marketplace) : DownloadResult

    data object RateLimited : DownloadResult

    /** No storage is configured or it cannot sign a link. */
    data object Unavailable : DownloadResult

    data class Link(val uri: URI, val expiresAt: Instant) : DownloadResult
}
