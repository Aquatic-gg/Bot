package gg.aquatic.bot.ticket

import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.Validation
import net.dv8tion.jda.api.components.label.Label
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.components.textinput.TextInput
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TicketFormTest {
    private fun product(id: Long, slug: String = "plugin$id", status: ProductStatus = ProductStatus.ACTIVE): Product {
        val now = OffsetDateTime.parse("2026-01-01T00:00:00Z")
        return Product(id, slug, "Plugin $id", null, null, null, null, status, now, now, emptyList())
    }

    private val crates = product(7, "crates")

    private fun raw(
        product: String? = "7",
        mc: String? = "1.21.4",
        software: String? = "Paper",
        version: String? = "4.2.0",
        link: String? = null,
    ) = RawTicketForm(product, mc, software, version, link)

    private fun parse(raw: RawTicketForm, products: List<Product> = listOf(crates)) = TicketForm.parse(raw, products)

    private fun valid(raw: RawTicketForm, products: List<Product> = listOf(crates)): TicketForm =
        assertIs<Validation.Valid<TicketForm>>(parse(raw, products)).value

    @Test
    fun `a complete form is accepted and trimmed, an empty log link is none`() {
        val form = valid(raw(mc = " 1.21.4 ", link = "  "))

        assertEquals(TicketForm(7, "1.21.4", "Paper", "4.2.0", null), form)
    }

    @Test
    fun `log links that are not plain https addresses are refused`() {
        val refused = listOf(
            "http://mclo.gs/abc",
            "javascript:alert(1)",
            "ftp://example.com/log",
            "https://user:pass@example.com/log",
            "https://example.com/a log",
            "https:///nohost",
            "https://" + "a".repeat(190) + ".example.com/x",
            "mclo.gs/abc",
        )

        for (link in refused) {
            assertIs<Validation.Invalid>(parse(raw(link = link)), "accepted: $link")
        }
    }

    @Test
    fun `an https log link up to 200 characters is accepted`() {
        val link = "https://example.com/" + "a".repeat(200 - "https://example.com/".length)
        assertEquals(200, link.length)

        assertEquals(link, valid(raw(link = link)).logLink)
        assertIs<Validation.Invalid>(parse(raw(link = link + "a")))
    }

    @Test
    fun `plugin versions allow only letters, digits and dots, pluses, underscores and dashes up to 32`() {
        for (good in listOf("1", "4.2.0-beta+7", "v2_1", "A".repeat(32))) assertEquals(good, valid(raw(version = good)).pluginVersion)
        for (bad in listOf("", " ", null, "1.0 beta", "1.0\n2", "<b>1</b>", "A".repeat(33))) {
            assertIs<Validation.Invalid>(parse(raw(version = bad)), "accepted: $bad")
        }
    }

    @Test
    fun `server details are bounded and single line`() {
        assertIs<Validation.Invalid>(parse(raw(mc = "1".repeat(17))))
        assertIs<Validation.Invalid>(parse(raw(mc = "")))
        assertIs<Validation.Invalid>(parse(raw(software = "S".repeat(33))))
        assertIs<Validation.Invalid>(parse(raw(software = "Paper\nSpigot")))
        assertEquals("1".repeat(16), valid(raw(mc = "1".repeat(16))).mcVersion)
    }

    @Test
    fun `only an active product that was offered can be chosen`() {
        val archived = product(8, "old", ProductStatus.ARCHIVED)
        val products = listOf(crates, archived)

        assertEquals(7, valid(raw(product = "7"), products).productId)
        assertIs<Validation.Invalid>(parse(raw(product = "8"), products))
        assertIs<Validation.Invalid>(parse(raw(product = "99"), products))
        assertIs<Validation.Invalid>(parse(raw(product = "crates"), products))
        assertIs<Validation.Invalid>(parse(raw(product = null), products))
    }

    @Test
    fun `26 products fall back to typing the slug instead of a select with too many options`() {
        val products = (1L..26L).map { product(it) }

        val modal = assertNotNull(TicketModal.build("ticket:modal", products))
        val first = assertIs<Label>(modal.components.first())
        assertIs<TextInput>(first.child)
        assertEquals(5, modal.components.size)
        assertEquals(26, valid(raw(product = "plugin26"), products).productId)
        assertIs<Validation.Invalid>(parse(raw(product = "26"), products))
    }

    @Test
    fun `25 products are offered in a select that holds all five components`() {
        val products = (1L..25L).map { product(it) }

        val modal = assertNotNull(TicketModal.build("ticket:modal", products))
        val select = assertIs<StringSelectMenu>(assertIs<Label>(modal.components.first()).child)
        assertEquals(25, select.options.size)
        assertEquals(5, modal.components.size)
        assertEquals(25, valid(raw(product = "25"), products).productId)
    }

    @Test
    fun `no active product means no modal`() {
        assertNull(TicketModal.build("ticket:modal", listOf(product(1, status = ProductStatus.ARCHIVED))))
        assertTrue(TicketForm.choices(emptyList()).isEmpty())
    }
}
