package gg.aquatic.bot.app

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.StaffPermissionRoutes
import gg.aquatic.bot.api.write.AdminProductRoutes
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import java.time.Clock

/** The signed service API: one signature check and replay memory shared by every route in it. */
object ServiceRoutes {
    fun create(
        keys: ServiceKeys,
        directory: StaffDirectory,
        permissions: RolePermissions,
        products: ProductService,
        audit: RejectionAudit,
        trustProxy: Boolean,
        clock: Clock,
    ): List<HttpRoutes> {
        val signature = RequestSignature(keys, clock)
        val replay = ReplayGuard(clock)
        return listOf(
            AdminProductRoutes(
                signature,
                replay,
                directory,
                permissions,
                products,
                audit,
                ApiRateGuard(clock, trustProxy, ApiRateGuard.WRITE_PER_CLIENT, ApiRateGuard.WRITE_TOTAL),
            ),
            StaffPermissionRoutes(
                signature,
                replay,
                directory,
                permissions,
                audit,
                ApiRateGuard(clock, trustProxy, ApiRateGuard.WRITE_PER_CLIENT, ApiRateGuard.WRITE_TOTAL),
            ),
        )
    }
}
