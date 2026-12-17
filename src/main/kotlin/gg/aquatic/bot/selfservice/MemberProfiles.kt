package gg.aquatic.bot.selfservice

import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.reconcile.AccessBlock
import gg.aquatic.bot.reconcile.AccessBlocks
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.TicketStore
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import java.time.Clock
import java.time.Duration
import java.time.Instant

internal class MemberProfiles(
    private val database: Database,
    private val policies: AccessPolicyStore,
    private val clock: Clock,
    private val blocks: AccessBlocks,
) {
    private val licenses = LicenseStore(database)
    private val grants = SubuserGrantStore(clock)

    suspend fun read(memberId: Long): String = database.transaction {
        val now = clock.instant()
        val cutoff = now.minus(SubuserService.INVITE_LIFETIME)
        val ids = LicenseTable.select(LicenseTable.id).where { LicenseTable.holderDiscordId eq memberId }
            .orderBy(LicenseTable.id, SortOrder.DESC).limit(PRODUCTS + 1).map { it[LicenseTable.id] }
        val own = licenses.read(this, ids.take(PRODUCTS)).filter { it.holderDiscordId == memberId }.asReversed()
        val shared = grants.sharedOn(this, own.map { it.id }, cutoff, SHARES + 1)
        val received = grants.receivedBy(this, memberId, cutoff, SHARES + 1)
        val sources = licenses.read(this, received.take(SHARES).map { it.licenseId }).associateBy { it.id }
        val blocked = blocks.of(sources.values.mapTo(mutableSetOf(memberId)) { it.holderDiscordId }).toSet()
        val tickets = TicketStore.recentOf(this, memberId, TICKETS + 1)
        val products = (own + sources.values).map { it.productId }.toSet()
        val grace = products.associateWith { policies.of(this, it).grace }
        val allIds = products + tickets.map { it.productId }
        val names = ProductTable.select(ProductTable.id, ProductTable.slug).where { ProductTable.id inList allIds }
            .associate { it[ProductTable.id] to it[ProductTable.slug] }

        fun product(id: Long) = names[id] ?: "Unknown product"
        fun isBlocked(user: Long, product: Long) = AccessBlock(user, null) in blocked || AccessBlock(user, product) in blocked
        fun access(license: License): String {
            val id = license.productId
            val restricted = isBlocked(memberId, id) || isBlocked(license.holderDiscordId, id)
            return accessLabel(license, now, grace.getValue(id), restricted)
        }
        buildString {
            append("## Your profile")
            append("\n### Your licenses")
            if (own.isEmpty()) append("\nNo licenses found.")
            for (license in own) {
                append("\n**${product(license.productId)}** · ${access(license)}")
            }
            if (ids.size > PRODUCTS) append("\nShowing the newest $PRODUCTS licenses.")
            append("\n### Sharing")
            if (shared.isEmpty() && received.isEmpty()) {
                if (ids.size > PRODUCTS) {
                    append("\nNo incoming shares or invitations, and none sent for the licenses above.")
                } else {
                    append("\nNo current shares or invitations.")
                }
            }
            for (grant in shared.take(SHARES)) {
                val license = own.first { it.id == grant.licenseId }
                val state = if (grant.status == SubuserStatus.PENDING) "Invitation sent" else "Shared by you"
                append("\n$state · ${product(license.productId)}")
            }
            for (grant in received.take(SHARES)) {
                val license = sources[grant.licenseId] ?: continue
                val state = if (grant.status == SubuserStatus.PENDING) "Invitation pending" else access(license)
                append("\nShared with you · ${product(license.productId)} · $state")
            }
            if (shared.size > SHARES || received.size > SHARES || ids.size > PRODUCTS) {
                append("\nShowing up to $SHARES shares each way, outgoing for the licenses above.")
            }
            append("\n### Recent tickets")
            if (tickets.isEmpty()) append("\nNo tickets found.")
            for (ticket in tickets.take(TICKETS)) {
                append("\n#${ticket.id} · ${product(ticket.productId)} · ${ticket.status.name.lowercase()}")
            }
            if (tickets.size > TICKETS) append("\nShowing the newest $TICKETS tickets.")
        }
    }

    private companion object {
        const val PRODUCTS = 10
        const val SHARES = 5
        const val TICKETS = 5

        fun accessLabel(license: License, now: Instant, grace: Duration, restricted: Boolean): String {
            val active = !restricted && license.grants(now, grace)
            val state = if (active) "Active" else "Inactive"
            val expiry = license.expiresAt ?: return state
            if (active && !expiry.isAfter(now)) return "Grace period until <t:${expiry.plus(grace).epochSecond}:d>"
            val label = if (expiry.isAfter(now)) "expires" else "expired"
            return "$state · $label <t:${expiry.epochSecond}:d>"
        }
    }
}
