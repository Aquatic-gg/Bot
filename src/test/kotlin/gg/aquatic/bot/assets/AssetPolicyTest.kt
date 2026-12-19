package gg.aquatic.bot.assets

import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.product.Marketplace
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Instant
import java.util.stream.Stream
import kotlin.test.Test
import kotlin.test.assertEquals

class AssetPolicyTest {
    @ParameterizedTest(name = "{0} {1} grant={2} -> {3}")
    @MethodSource("table")
    fun `the license state, the access and the grant decide`(state: String, access: AssetAccess, grant: Boolean, expected: AssetPolicy.Decision) {
        assertEquals(expected, AssetPolicy.of(listOf(licenseOf(state)), asset(access), grant, accessBlocked = false, now))
    }

    @Test
    fun `no license sees nothing`() {
        assertEquals(AssetPolicy.Decision.Hidden, AssetPolicy.of(emptyList(), asset(AssetAccess.OPEN), true, false, now))
    }

    @Test
    fun `a license of another product sees nothing`() {
        assertEquals(AssetPolicy.Decision.Hidden, AssetPolicy.of(listOf(license(productId = 2)), asset(AssetAccess.OPEN), true, false, now))
    }

    @Test
    fun `one visible license among dead ones is enough`() {
        val licenses = listOf(licenseOf("REVOKED"), licenseOf("EXPIRED"))
        assertEquals(AssetPolicy.Decision.Downloadable, AssetPolicy.of(licenses, asset(AssetAccess.OPEN), false, false, now))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("hiddenEvenWithGrant")
    fun `a ban, an archive or a missing file hides even a granted asset`(name: String, asset: Asset, blocked: Boolean) {
        assertEquals(AssetPolicy.Decision.Hidden, AssetPolicy.of(listOf(license()), asset, true, blocked, now))
    }

    companion object {
        private val now = Instant.parse("2026-06-01T10:00:00Z")

        private fun license(
            status: LicenseStatus = LicenseStatus.ACTIVE,
            suspended: Boolean = false,
            expiresAt: Instant? = null,
            productId: Long = 1,
        ) = License(1, productId, 5, LicenseSource.MANUAL, status, expiresAt, suspended)

        private fun licenseOf(state: String) = when (state) {
            "ACTIVE" -> license()
            "EXPIRED" -> license(expiresAt = now.minusSeconds(1))
            "SUSPENDED" -> license(suspended = true)
            "REVOKED" -> license(LicenseStatus.REVOKED)
            else -> license(LicenseStatus.REFUNDED)
        }

        private fun asset(access: AssetAccess, file: Boolean = true, archived: Boolean = false) = Asset(
            id = 9,
            productId = 1,
            title = "t",
            description = "",
            version = "",
            kind = AssetKind.CONFIG,
            access = access,
            unlockMarketplace = if (access == AssetAccess.REVIEW_LOCKED) Marketplace.BUILTBYBIT else null,
            file = if (file) AssetFile("k", "f.zip", 1, "a".repeat(64)) else null,
            downloadCount = 0,
            archivedAt = if (archived) now else null,
            createdAt = now,
            updatedAt = now,
        )

        @JvmStatic
        fun table(): Stream<Arguments> {
            val hidden = AssetPolicy.Decision.Hidden
            val downloadable = AssetPolicy.Decision.Downloadable
            val locked = AssetPolicy.Decision.Locked(Marketplace.BUILTBYBIT)
            return listOf("ACTIVE" to true, "EXPIRED" to true, "SUSPENDED" to false, "REVOKED" to false, "REFUNDED" to false)
                .flatMap { (state, sees) ->
                    listOf(
                        Arguments.of(state, AssetAccess.OPEN, false, if (sees) downloadable else hidden),
                        Arguments.of(state, AssetAccess.OPEN, true, if (sees) downloadable else hidden),
                        Arguments.of(state, AssetAccess.REVIEW_LOCKED, false, if (sees) locked else hidden),
                        Arguments.of(state, AssetAccess.REVIEW_LOCKED, true, if (sees) downloadable else hidden),
                    )
                }
                .stream()
        }

        @JvmStatic
        fun hiddenEvenWithGrant(): Stream<Arguments> = Stream.of(
            Arguments.of("access blocked by a ban", asset(AssetAccess.OPEN), true),
            Arguments.of("archived", asset(AssetAccess.OPEN, archived = true), false),
            Arguments.of("no file yet", asset(AssetAccess.OPEN, file = false), false),
        )
    }
}
