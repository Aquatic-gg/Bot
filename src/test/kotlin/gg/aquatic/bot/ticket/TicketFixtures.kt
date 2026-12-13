package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.reconcile.SubuserGrant
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.runBlocking
import kotlin.test.assertIs

/** A migrated database with the pieces the ticket integration tests share. */
internal class TicketFixtures {
    val clock = MutableClock()
    val database = PostgresTestDatabase.startedService()
    val audited = AuditedTransactions(database)
    val licenses = LicenseStore(database)
    val grants = mutableListOf<SubuserGrant>()
    val priority = SupportPriority(licenses) { grants.toList() }
    val staff = Actor.Staff(111L)
    val reason = checkNotNull(Reason.parse("because tests"))

    fun store(maxOpen: Int = 2) = TicketStore(database, priority, maxOpen, clock)

    fun product(slug: String = "crates"): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, "https://example.com/v", "1.21")).value
        assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
    }

    fun newTicket(opener: Long, productId: Long) = NewTicket(opener, productId, "1.21.4", "Paper", "4.2.0", null)
}
