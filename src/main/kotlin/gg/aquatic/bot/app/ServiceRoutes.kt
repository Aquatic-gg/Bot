package gg.aquatic.bot.app

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.StaffPermissionRoutes
import gg.aquatic.bot.api.staff.LicenseAdminRoutes
import gg.aquatic.bot.api.staff.UserLookupRoutes
import gg.aquatic.bot.api.write.AdminProductRoutes
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.subuser.SubuserService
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
        catalog: ProductCatalog,
        audit: RejectionAudit,
        trustProxy: Boolean,
        clock: Clock,
    ): List<HttpRoutes> {
        val signature = RequestSignature(keys, clock)
        val replay = ReplayGuard(clock)
        fun guard() = ApiRateGuard(clock, trustProxy, ApiRateGuard.WRITE_PER_CLIENT, ApiRateGuard.WRITE_TOTAL)
        return listOf(
            AdminProductRoutes(signature, replay, directory, permissions, products, audit, guard()),
            StaffPermissionRoutes(signature, replay, directory, permissions, audit, guard()),
            UserLookupRoutes(signature, replay, directory, permissions, lookup, audit, guard()),
            LicenseAdminRoutes(signature, replay, directory, permissions, licenses, subusers, catalog, audit, guard()),
        )
    }
}
