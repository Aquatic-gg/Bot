package gg.aquatic.bot.panel.screen

import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductPatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProductFormTest {
    private val reason = "reason" to "because tests"

    @Test
    fun `every invalid field is reported with its own message`() {
        val result = ProductForm.create(
            mapOf("slug" to "Bad Slug", "name" to "two\nlines", "version_source" to "http://x", "supported_versions" to "abc", "reason" to "x"),
        )
        val errors = assertIs<ProductForm.Result.Invalid>(result).errors
        assertEquals(setOf("slug", "name", "version_source", "supported_versions", "reason"), errors.keys)
    }

    @Test
    fun `a valid create is trimmed and optional fields may be empty`() {
        val result = ProductForm.create(
            mapOf("slug" to " crates ", "name" to " Aquatic Crates ", "version_source" to "  ", "supported_versions" to "1.21", reason),
        )
        val valid = assertIs<ProductForm.Result.Valid<ProductInput>>(result)
        assertEquals(ProductInput("crates", "Aquatic Crates", null, null, null, "1.21"), valid.value)
        assertEquals("because tests", valid.reason.text)
    }

    @Test
    fun `a missing field is an error not a crash`() {
        val errors = assertIs<ProductForm.Result.Invalid>(ProductForm.create(emptyMap())).errors
        assertEquals(setOf("slug", "name", "reason"), errors.keys)
    }

    @Test
    fun `edit keeps an empty field unless its clear box is ticked`() {
        val kept = ProductForm.edit(mapOf("name" to "New", reason))
        assertEquals(
            ProductPatch(null, "New", Change.Keep, Change.Keep, Change.Keep, Change.Keep),
            assertIs<ProductForm.Result.Valid<ProductPatch>>(kept).value,
        )
        val cleared = ProductForm.edit(mapOf("clear_version_source" to "on", "version_source" to "", reason))
        assertEquals(
            ProductPatch(null, null, Change.Keep, Change.Keep, Change.To(null), Change.Keep),
            assertIs<ProductForm.Result.Valid<ProductPatch>>(cleared).value,
        )
    }

    @Test
    fun `edit refuses a value together with its clear box and validates changed fields`() {
        val both = ProductForm.edit(mapOf("supported_versions" to "1.21", "clear_supported_versions" to "on", reason))
        assertEquals(setOf("supported_versions"), assertIs<ProductForm.Result.Invalid>(both).errors.keys)
        val bad = ProductForm.edit(mapOf("new_slug" to "NO", "version_source" to "ftp://x", reason))
        assertEquals(setOf("new_slug", "version_source"), assertIs<ProductForm.Result.Invalid>(bad).errors.keys)
    }

    @Test
    fun `a listing form reports url price and currency together`() {
        val bad = ProductForm.listing(Marketplace.POLYMART, mapOf("url" to "https://evil.io/x", "price" to "-1", "currency" to "GBP", reason))
        assertEquals(setOf("url", "price", "currency"), assertIs<ProductForm.Result.Invalid>(bad).errors.keys)
        val good = ProductForm.listing(Marketplace.POLYMART, mapOf("url" to "https://polymart.org/p", "price" to "9.99", "currency" to "eur", reason))
        val listing = assertIs<ProductForm.Result.Valid<*>>(good).value.toString()
        assertEquals(true, listing.contains("999") && listing.contains(ListingCurrency.EUR.name))
    }

    @Test
    fun `marketplace is matched exactly`() {
        assertEquals(Marketplace.SPIGOTMC, ProductForm.marketplace("SPIGOTMC"))
        assertEquals(null, ProductForm.marketplace("spigotmc"))
        assertEquals(null, ProductForm.marketplace(""))
    }

    @Test
    fun `a reason only form needs a valid reason`() {
        assertIs<ProductForm.Result.Valid<Unit>>(ProductForm.reasonOnly(mapOf(reason)))
        assertEquals(setOf("reason"), assertIs<ProductForm.Result.Invalid>(ProductForm.reasonOnly(mapOf("reason" to "no\u0007"))).errors.keys)
    }
}
