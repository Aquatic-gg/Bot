package gg.aquatic.bot.product

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@Tag("integration")
class ProductChangeListenerIT {
    private val database = PostgresTestDatabase.startedService()
    private var announced = 0
    private val service = ProductService(AuditedTransactions(database), changeListener = { announced++ })
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun input(slug: String) =
        assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Aquatic Crates", null, null, null, null)).value

    @Test
    fun `the listener hears every committed write once and a refused write not at all`() = runBlocking {
        service.create(staff, reason, input("crates"))
        assertEquals(1, announced)

        val duplicate = service.create(staff, reason, input("crates"))
        assertEquals(ProductResult.Rejected(ProductError.SlugTaken("crates")), duplicate)
        assertEquals(1, announced)

        service.archive(staff, reason, "crates")
        assertEquals(2, announced)

        service.archive(staff, reason, "crates")
        assertEquals(2, announced)
    }

    @Test
    fun `a listener that throws does not fail the write`() = runBlocking {
        val failing = ProductService(AuditedTransactions(database), changeListener = { error("listener down") })

        val result = failing.create(staff, reason, input("tags"))

        assertIs<ProductResult.Ok<Product>>(result)
    }
}
