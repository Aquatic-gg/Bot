package gg.aquatic.bot.license

import kotlinx.coroutines.CancellationException
import org.slf4j.Logger

/**
 * Seam for whatever must react when a license stops granting (expiry, revoke, suspension, blacklist), such as marking
 * open tickets. It is called after the change has committed, and holds no ticket code. Delivery is at least once per
 * license: a license withheld by a suspension or blacklist is announced again when it is later revoked, refunded or
 * expires, so an implementation must be idempotent.
 */
fun interface LicenseInactiveListener {
    suspend fun inactive(licenseId: Long, holderDiscordId: Long, productId: Long)

    companion object {
        val None = LicenseInactiveListener { _, _, _ -> }
    }
}

/** Tells the listener of [license]; a failing listener is logged to [logger] and never thrown, a cancellation is. */
suspend fun LicenseInactiveListener.announce(license: License, logger: Logger) =
    announce(license.id, license.holderDiscordId, license.productId, logger)

/** Same as the [License] overload, for a caller that holds only the ids. */
suspend fun LicenseInactiveListener.announce(licenseId: Long, holderDiscordId: Long, productId: Long, logger: Logger) {
    try {
        inactive(licenseId, holderDiscordId, productId)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        logger.error("The inactive-license listener failed for license {}", licenseId, failure)
    }
}
