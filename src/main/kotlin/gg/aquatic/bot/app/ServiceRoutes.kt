package gg.aquatic.bot.app

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.StaffPermissionRoutes
import gg.aquatic.bot.api.staff.AssetAdminRoutes
import gg.aquatic.bot.api.staff.AssetAdminServices
import gg.aquatic.bot.api.staff.AuditRoutes
import gg.aquatic.bot.api.staff.LicenseAdminRoutes
import gg.aquatic.bot.api.staff.MemberSearchRoutes
import gg.aquatic.bot.api.staff.PunishmentRoutes
import gg.aquatic.bot.api.staff.StaffListRoutes
import gg.aquatic.bot.api.staff.ReviewAdminRoutes
import gg.aquatic.bot.api.staff.TicketQueueRoutes
import gg.aquatic.bot.api.staff.UserLookupRoutes
import gg.aquatic.bot.api.write.AdminProductRoutes
import gg.aquatic.bot.api.write.ListingVersionRoutes
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.lookup.MemberSearch
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.marketplace.version.MarketplaceVersionService
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewSearch
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.ticket.TicketQueue
import java.time.Clock

/** The signed service API: one signature check and replay memory shared by every route in it. */
object ServiceRoutes {
    fun create(
        keys: ServiceKeys,
        directory: StaffDirectory,
        permissions: RolePermissions,
        products: ProductService,
        licenses: LicenseService,
        subusers: SubuserService,
        lookup: UserLookup,
        tickets: TicketQueue,
        punishments: PunishmentService,
        standings: MemberStandings,
        audits: AuditQuery,
        lists: StaffLists,
        reviewSearch: ReviewSearch,
        reviewModeration: ReviewModeration,
        reviewImporter: ReviewImporter,
        memberSearch: MemberSearch,
        catalog: ProductCatalog,
        audit: RejectionAudit,
        trail: StaffAuditTrail,
        versions: MarketplaceVersionService?,
        assets: AssetAdminServices,
        trustProxy: Boolean,
        clock: Clock,
    ): List<HttpRoutes> {
        val signature = RequestSignature(keys, clock)
        val replay = ReplayGuard(clock)
        fun guard() = ApiRateGuard(clock, trustProxy, ApiRateGuard.WRITE_PER_CLIENT, ApiRateGuard.WRITE_TOTAL)
        return listOf(
            AdminProductRoutes(signature, replay, directory, permissions, products, audit, guard()),
            ListingVersionRoutes(signature, replay, directory, permissions, versions, trail, audit, guard(), clock),
            StaffPermissionRoutes(signature, replay, directory, permissions, audit, guard()),
            UserLookupRoutes(signature, replay, directory, permissions, lookup, audit, guard()),
            TicketQueueRoutes(signature, replay, directory, permissions, tickets, catalog, audit, guard()),
            LicenseAdminRoutes(signature, replay, directory, permissions, licenses, subusers, catalog, audit, guard()),
            PunishmentRoutes(signature, replay, directory, permissions, lookup, punishments, standings, catalog, audit, guard()),
            AuditRoutes(signature, replay, directory, permissions, audits, catalog, audit, guard()),
            StaffListRoutes(signature, replay, directory, permissions, lists, catalog, audit, guard()),
            ReviewAdminRoutes(signature, replay, directory, permissions, reviewSearch, reviewModeration, reviewImporter, catalog, audit, guard()),
            MemberSearchRoutes(signature, replay, directory, permissions, memberSearch, audit, guard()),
            AssetAdminRoutes(signature, replay, directory, permissions, assets, catalog, trail, audit, guard(), clock),
        )
    }
}
