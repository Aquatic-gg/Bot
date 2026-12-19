package gg.aquatic.bot.persistence

import gg.aquatic.bot.assets.AssetDownloadTable
import gg.aquatic.bot.assets.AssetTable
import gg.aquatic.bot.assets.AssetUploadTable
import gg.aquatic.bot.assets.grant.AssetGrantTable
import gg.aquatic.bot.assets.unlock.ReviewCheckTable
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.expiry.LicenseNoticeTable
import gg.aquatic.bot.license.AccessPolicyTable
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.marketplace.poll.MarketplacePollStateTable
import gg.aquatic.bot.marketplace.store.MarketplacePurchaseTable
import gg.aquatic.bot.marketplace.version.MarketplaceVersionTable
import gg.aquatic.bot.privacy.ErasedPaymentTable
import gg.aquatic.bot.privacy.ErasureCutoffTable
import gg.aquatic.bot.privacy.ErasureRequestTable
import gg.aquatic.bot.product.ProductListingTable
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.product.RetiredRoleTable
import gg.aquatic.bot.punishment.BlacklistedPaymentTable
import gg.aquatic.bot.punishment.PunishmentTable
import gg.aquatic.bot.release.ReleaseClaimTable
import gg.aquatic.bot.reviewfeed.store.ReviewFeedTable
import gg.aquatic.bot.reviewfeed.store.ReviewSourceTable
import gg.aquatic.bot.reviews.store.ReviewTable
import gg.aquatic.bot.showcase.ShowcaseMessageTable
import gg.aquatic.bot.stats.ProductStatsTable
import gg.aquatic.bot.subuser.SubuserGrantTable
import gg.aquatic.bot.ticket.TicketTable
import gg.aquatic.bot.ticket.TicketTranscriptTable
import gg.aquatic.bot.ticket.TranscriptPartTable
import gg.aquatic.bot.verify.review.VerificationReviewTable
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.testing.SchemaDrift
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertTrue

@Tag("integration")
class SchemaDriftIT {
    private val allTables = listOf(
        SubjectTable, AuditTable, ProductTable, ProductListingTable, LicenseTable, RetiredRoleTable,
        AccessPolicyTable, LicenseNoticeTable, SubuserGrantTable, PunishmentTable, BlacklistedPaymentTable,
        TicketTable, TicketTranscriptTable, ProductStatsTable, ShowcaseMessageTable, ReleaseClaimTable,
        MarketplacePurchaseTable, MarketplacePollStateTable, VerificationReviewTable,
        ReviewFeedTable, ReviewSourceTable, ErasureRequestTable, ErasedPaymentTable, ErasureCutoffTable, TranscriptPartTable,
        MarketplaceVersionTable, ReviewTable, AssetTable, AssetUploadTable, AssetDownloadTable, AssetGrantTable, ReviewCheckTable,
    )

    @Test
    fun `migrations produce the schema the Exposed tables declare`() {
        val database = PostgresTestDatabase.fresh(migrate = false)
        val registry = MigrationRegistry.build { sql(Migrations.LOCATION) }

        val report = SchemaDrift.check(database, registry, allTables)

        assertTrue(report.isClean, report.toString())
    }
}
