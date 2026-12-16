package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.reconcile.SubuserGrant
import java.time.Duration
import kotlin.test.assertIs

/** A migrated database with the pieces the ticket integration tests share. */
internal class TicketFixtures {
    val access = ExpiryFixture()
    val clock = access.clock
    val database = access.database
    val audited = access.audited
    val licenses = access.licenses
    val punishments = PunishmentStore(
        database, audited, PunishmentCascade(ReconcileTrigger.None, access.dms, LicenseInactiveListener.None),
        access.grants, licenses, access.policies, clock,
    )
    val grants = mutableListOf<SubuserGrant>()
    val priority = SupportPriority(licenses) { grants.toList() }
    val staff = Actor.Staff(111L)
    val reason = checkNotNull(Reason.parse("because tests"))

    fun store(maxOpen: Int = 2) = TicketStore(database, priority, punishments, maxOpen, clock)

    suspend fun ban(user: Long, product: Long? = null, duration: Duration? = null): Long {
        val request = PunishmentRequest(user, PunishmentType.TICKET_BAN, product, duration)
        return assertIs<PunishResult.Created>(punishments.create(staff, reason, request)).punishment.id
    }

    fun product(slug: String = "crates"): Long = access.product(slug)

    fun newTicket(opener: Long, productId: Long) = NewTicket(opener, productId, "1.21.4", "Paper", "4.2.0", null)
}
