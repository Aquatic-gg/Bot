package gg.aquatic.bot.assets.command

import gg.aquatic.bot.assets.Asset
import gg.aquatic.bot.assets.AssetPolicy
import gg.aquatic.bot.assets.download.DownloadResult
import gg.aquatic.bot.assets.unlock.UnlockResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.verify.VerifyText
import java.time.Duration
import java.time.Instant
import java.util.Locale

/** What members read from `/assets`. Every outcome has a fixed text: nothing a marketplace or the storage answered reaches a member. */
object AssetText {
    const val GENERIC = "That button is no longer valid. Run /assets again."
    const val NOT_IN_SERVER = "Use this command in the server."
    const val NONE = "No assets for your products."
    const val UNKNOWN_PRODUCT = "I don't know that product."
    const val UNAVAILABLE = "That asset isn't available to you."
    const val PICK = "Pick an asset below to download it or to unlock it."

    private const val LINES_LIMIT = 1900
    private const val LINE_LIMIT = 150
    private const val KIB = 1024L

    fun marker(decision: AssetPolicy.Decision, asset: Asset): String = when (decision) {
        AssetPolicy.Decision.Hidden -> "unavailable"
        is AssetPolicy.Decision.Locked -> locked(decision.marketplace)
        AssetPolicy.Decision.Downloadable -> if (asset.unlockMarketplace == null) "open" else "unlocked"
    }

    fun line(asset: Asset, marker: String): String {
        val version = if (asset.version.isBlank()) "" else " v${asset.version}"
        return "**${asset.title}**$version, ${asset.kind.name.lowercase(Locale.ROOT).replace('_', ' ')}, ${size(asset.file?.sizeBytes ?: 0)} - $marker".take(LINE_LIMIT)
    }

    fun listing(lines: List<String>): String = "$PICK\n${lines.joinToString("\n")}".take(LINES_LIMIT)

    fun detail(asset: Asset, productName: String, marker: String): String =
        "${line(asset, marker)}\n$productName\n${asset.description.take(LINES_LIMIT / 2)}".take(LINES_LIMIT)

    fun unlock(result: UnlockResult): String = when (result) {
        UnlockResult.NoAccess -> UNAVAILABLE
        UnlockResult.AlreadyOpen -> "You can already download it."
        is UnlockResult.ManualOnly -> "Reviews on ${result.marketplace.displayName} can't be checked automatically; open a ticket and staff will unlock it."
        UnlockResult.NotLinked -> "Link your BuiltByBit purchase with /verify first, then check again."
        is UnlockResult.Cooldown -> "Please wait ${VerifyText.waitText(Duration.ofSeconds(result.seconds))} before checking again."
        UnlockResult.Busy -> "Too many review checks right now. Try again in a minute."
        UnlockResult.Unavailable -> "BuiltByBit can't be checked right now. Nothing was changed; try again later."
        UnlockResult.NotFound -> "No review by your linked BuiltByBit account was found. Leave a review, then check again."
        UnlockResult.Unlocked -> "Review found. The asset is unlocked; you can download it now."
    }

    fun download(result: DownloadResult, now: Instant): String = when (result) {
        DownloadResult.Refused -> UNAVAILABLE
        is DownloadResult.Locked -> if (result.marketplace == Marketplace.BUILTBYBIT) {
            "It is locked. A BuiltByBit review unlocks it: use Check my review."
        } else {
            "It is locked. Reviews on ${result.marketplace.displayName} can't be checked automatically; open a ticket and staff will unlock it."
        }
        DownloadResult.RateLimited -> "You downloaded a lot recently. Try again in a few minutes."
        DownloadResult.Unavailable -> "Downloads are unavailable right now. Try again later."
        is DownloadResult.Link -> {
            val minutes = ((Duration.between(now, result.expiresAt).seconds + MINUTE - 1) / MINUTE).coerceAtLeast(1)
            "Your download link expires in $minutes ${if (minutes == 1L) "minute" else "minutes"}. It is meant for you only; don't share it.\n<${result.uri}>"
        }
    }

    private fun locked(marketplace: Marketplace): String =
        if (marketplace == Marketplace.BUILTBYBIT) "locked: review on BuiltByBit" else "locked: staff unlock only"

    private fun size(bytes: Long): String = when {
        bytes < KIB -> "$bytes B"
        bytes < KIB * KIB -> String.format(Locale.ROOT, "%.1f KiB", bytes.toDouble() / KIB)
        bytes < KIB * KIB * KIB -> String.format(Locale.ROOT, "%.1f MiB", bytes.toDouble() / (KIB * KIB))
        else -> String.format(Locale.ROOT, "%.1f GiB", bytes.toDouble() / (KIB * KIB * KIB))
    }

    private const val MINUTE = 60L
}
