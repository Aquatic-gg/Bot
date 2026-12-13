package gg.aquatic.bot.license

/**
 * Seam for whatever must react when a license stops granting (expiry, revoke, suspension, blacklist), such as marking
 * open tickets. It is called once per license, after the change has committed, and holds no ticket code.
 */
fun interface LicenseInactiveListener {
    suspend fun inactive(licenseId: Long, holderDiscordId: Long, productId: Long)

    companion object {
        val None = LicenseInactiveListener { _, _, _ -> }
    }
}
