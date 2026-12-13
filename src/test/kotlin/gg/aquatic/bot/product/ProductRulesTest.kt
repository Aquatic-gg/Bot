package gg.aquatic.bot.product

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProductRulesTest {
    private fun accepted(validation: Validation<*>) = validation is Validation.Valid

    @Test
    fun `a ping role equal to the product role is refused when both are given`() {
        assertEquals(false, accepted(ProductRules.input("crates", "Crates", 5L, null, null, null, pingRoleId = 5L)))
        assertEquals(true, accepted(ProductRules.input("crates", "Crates", 5L, null, null, null, pingRoleId = 6L)))
        assertEquals(false, accepted(ProductRules.patch(discordRoleId = Change.To(5L), pingRoleId = Change.To(5L))))
        assertEquals(true, accepted(ProductRules.patch(discordRoleId = Change.To(5L), pingRoleId = Change.To(6L))))
        assertEquals(true, accepted(ProductRules.patch(discordRoleId = Change.To(5L), pingRoleId = Change.To(null))))
    }

    @Test
    fun `slug table`() {
        val cases = mapOf(
            "ab" to true,
            "crates-4" to true,
            "a".repeat(32) to true,
            "a".repeat(33) to false,
            "a" to false,
            "" to false,
            "-ab" to false,
            "ab-" to false,
            "Crates" to false,
            "cra tes" to false,
            "cra_tes" to false,
            "crates\n" to true,
            "cr\nates" to false,
            "../etc" to false,
        )
        cases.forEach { (slug, expected) -> assertEquals(expected, accepted(ProductRules.slug(slug)), "slug '$slug'") }
    }

    @Test
    fun `name table`() {
        val cases = mapOf(
            "Aquatic Crates" to true,
            "x" to true,
            "n".repeat(100) to true,
            "n".repeat(101) to false,
            "" to false,
            "   " to false,
            "two\nlines" to false,
            "tab\there" to false,
        )
        cases.forEach { (name, expected) -> assertEquals(expected, accepted(ProductRules.name(name)), "name '$name'") }
    }

    @Test
    fun `listing url table`() {
        val cases = listOf(
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.1/", true),
            Triple(Marketplace.BUILTBYBIT, "https://www.builtbybit.com/resources/crates.1/", true),
            Triple(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/crates.1/", true),
            Triple(Marketplace.POLYMART, "https://polymart.org/product/1", true),
            Triple(Marketplace.BUILTBYBIT, "javascript:alert(1)", false),
            Triple(Marketplace.BUILTBYBIT, "http://builtbybit.com/resources/1", false),
            Triple(Marketplace.BUILTBYBIT, "https://evil-builtbybit.com/resources/1", false),
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com.evil.io/resources/1", false),
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com@evil.io/", false),
            Triple(Marketplace.BUILTBYBIT, "https://evil.io/builtbybit.com", false),
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com:8443/x", false),
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com/with space", false),
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com/x\nnext", false),
            Triple(Marketplace.SPIGOTMC, "https://builtbybit.com/resources/1", false),
            Triple(Marketplace.BUILTBYBIT, "https://builtbybit.com/" + "a".repeat(300), false),
            Triple(Marketplace.BUILTBYBIT, "", false),
        )
        cases.forEach { (marketplace, url, expected) ->
            assertEquals(expected, accepted(ProductRules.listing(marketplace, url, "1", "USD")), "url '$url' on $marketplace")
        }
    }

    @Test
    fun `listing url length boundary is 300`() {
        val prefix = "https://builtbybit.com/"
        assertEquals(true, accepted(ProductRules.listing(Marketplace.BUILTBYBIT, prefix + "a".repeat(300 - prefix.length), "1", "USD")))
        assertEquals(false, accepted(ProductRules.listing(Marketplace.BUILTBYBIT, prefix + "a".repeat(301 - prefix.length), "1", "USD")))
    }

    @Test
    fun `price table gives minor units`() {
        val cases = mapOf(
            "0" to 0,
            "9.99" to 999,
            "9.9" to 990,
            "10" to 1000,
            "10000" to 1_000_000,
            "10000.00" to 1_000_000,
        )
        cases.forEach { (price, minor) ->
            val result = ProductRules.listing(Marketplace.POLYMART, "https://polymart.org/p", price, "EUR")
            assertEquals(minor, (assertIs<Validation.Valid<ListingInput>>(result, "price $price")).value.listing.priceMinor)
        }
    }

    @Test
    fun `hostile prices are refused`() {
        listOf("10000.001", "10000.01", "10001", "-1", "1.234", "", "abc", "1,5", "1e3", " ", "100000", ".5").forEach { price ->
            assertEquals(
                false,
                accepted(ProductRules.listing(Marketplace.POLYMART, "https://polymart.org/p", price, "USD")),
                "price '$price'",
            )
        }
    }

    @Test
    fun `currency table`() {
        assertEquals(true, accepted(ProductRules.listing(Marketplace.POLYMART, "https://polymart.org/p", "1", "eur")))
        listOf("GBP", "", "US", "USDD").forEach { currency ->
            assertEquals(false, accepted(ProductRules.listing(Marketplace.POLYMART, "https://polymart.org/p", "1", currency)), currency)
        }
    }

    @Test
    fun `supported versions table`() {
        val cases = mapOf(
            "1.20-1.21.x" to true,
            "1.8, 1.12.2+" to true,
            "1" to true,
            "1" + "0".repeat(99) to true,
            "1" + "0".repeat(100) to false,
            "" to false,
            ".1" to false,
            "x" to false,
            "1.20; DROP" to false,
            "1.20\n1.21" to false,
        )
        cases.forEach { (versions, expected) ->
            assertEquals(expected, accepted(ProductRules.supportedVersions(versions)), "versions '$versions'")
        }
    }

    @Test
    fun `version source must be a short https url`() {
        assertEquals(true, accepted(ProductRules.versionSource("https://example.com/versions.json")))
        listOf("http://example.com/v", "ftp://example.com/v", "javascript:1", "https://", "https://u:p@example.com/v", "").forEach {
            assertEquals(false, accepted(ProductRules.versionSource(it)), "source '$it'")
        }
    }

    @Test
    fun `bstats plugin id table`() {
        val cases = mapOf(1 to true, 3_456 to true, 9_999_999 to true, 10_000_000 to false, 0 to false, -5 to false)
        cases.forEach { (id, expected) -> assertEquals(expected, accepted(ProductRules.bstatsId(id)), "id $id") }
    }

    @Test
    fun `github repository is owner slash name, lower-cased, and a repository address is reduced to it`() {
        val valid = mapOf(
            "Aquatic-gg/Bot" to "aquatic-gg/bot",
            "  owner/my.repo_1 " to "owner/my.repo_1",
            "https://github.com/Aquatic-gg/Bot" to "aquatic-gg/bot",
            "https://github.com/aquatic-gg/bot/" to "aquatic-gg/bot",
            "https://www.github.com/a/b" to "a/b",
            "https://github.com/Aquatic-gg/Crates.git" to "aquatic-gg/crates",
            "aquatic-gg/crates.git" to "aquatic-gg/crates",
        )
        valid.forEach { (raw, expected) ->
            assertEquals(expected, assertIs<Validation.Valid<String>>(ProductRules.githubRepo(raw), raw).value)
        }
        listOf(
            "", "owner", "owner/", "/name", "a/b/c", "owner/na me", "owner/..", "owner/.", "-/x".repeat(2), "ow ner/x", "o/" + "n".repeat(101),
            "https://github.com/a/b/releases", "http://github.com/a/b", "https://gitlab.com/a/b", "https://github.com/a", "a/b\nc", "../../etc/passwd",
            "o".repeat(40) + "/x",
        ).forEach { assertEquals(false, accepted(ProductRules.githubRepo(it)), "repo '$it'") }
    }

    @Test
    fun `input and patch carry the source fields and refuse bad ones`() {
        val good = ProductRules.input("crates", "Crates", null, null, null, null, bstatsPluginId = 77, githubRepo = "A/B", pingRoleId = 9L)
        assertEquals(
            ProductInput("crates", "Crates", null, null, null, null, 77, "a/b", 9L),
            assertIs<Validation.Valid<ProductInput>>(good).value,
        )
        assertEquals(false, accepted(ProductRules.input("crates", "Crates", null, null, null, null, bstatsPluginId = 0)))
        assertEquals(false, accepted(ProductRules.input("crates", "Crates", null, null, null, null, githubRepo = "nope")))
        assertEquals(false, accepted(ProductRules.input("crates", "Crates", null, null, null, null, pingRoleId = 0L)))

        val patch = ProductRules.patch(bstatsPluginId = Change.To(5), githubRepo = Change.To(null), pingRoleId = Change.To(null))
        assertEquals(
            ProductPatch(null, null, Change.Keep, Change.Keep, Change.Keep, Change.Keep, Change.To(5), Change.To(null), Change.To(null)),
            assertIs<Validation.Valid<ProductPatch>>(patch).value,
        )
        assertEquals(false, accepted(ProductRules.patch(bstatsPluginId = Change.To(10_000_000))))
        assertEquals(false, accepted(ProductRules.patch(githubRepo = Change.To("a/b/c"))))
        assertEquals(false, accepted(ProductRules.patch(pingRoleId = Change.To(-1L))))
    }

    @Test
    fun `input reports the first bad field and builds a trimmed value otherwise`() {
        val good = ProductRules.input("  crates ", " Aquatic Crates ", 5L, 6L, "https://example.com/v", "1.21")
        assertEquals(
            ProductInput("crates", "Aquatic Crates", 5L, 6L, "https://example.com/v", "1.21"),
            assertIs<Validation.Valid<ProductInput>>(good).value,
        )
        assertEquals(false, accepted(ProductRules.input("crates", "ok", 0L, null, null, null)))
        assertEquals(false, accepted(ProductRules.input("crates", "two\nlines", null, null, null, null)))
        assertEquals(false, accepted(ProductRules.input("Bad Slug", "ok", null, null, null, null)))
    }

    @Test
    fun `listing composes the field rules with unchanged messages`() {
        val url = "https://polymart.org/p"
        val badUrl = ProductRules.listingUrl(Marketplace.POLYMART, "http://polymart.org/p")
        val badPrice = ProductRules.price("1.234")
        val badCurrency = ProductRules.currency("GBP")
        assertEquals(Validation.Invalid("The listing URL must be an https URL."), badUrl)
        assertEquals(Validation.Invalid("The price must be a number from 0 to 10000 with at most two decimals, such as 9.99."), badPrice)
        assertEquals(Validation.Invalid("The currency must be one of USD, EUR."), badCurrency)
        assertEquals<Validation<Any?>>(badUrl, ProductRules.listing(Marketplace.POLYMART, "http://polymart.org/p", "1.234", "GBP"))
        assertEquals<Validation<Any?>>(badPrice, ProductRules.listing(Marketplace.POLYMART, url, "1.234", "GBP"))
        assertEquals<Validation<Any?>>(badCurrency, ProductRules.listing(Marketplace.POLYMART, url, "1", "GBP"))
        assertEquals<Validation<String>>(Validation.Valid(url), ProductRules.listingUrl(Marketplace.POLYMART, " $url "))
        assertEquals<Validation<Int>>(Validation.Valid(999), ProductRules.price(" 9.99 "))
        assertEquals<Validation<ListingCurrency>>(Validation.Valid(ListingCurrency.EUR), ProductRules.currency(" eur "))
    }

    @Test
    fun `patch validates only what it changes and clearing is allowed`() {
        val cleared = ProductRules.patch(discordRoleId = Change.To(null), versionSource = Change.To(null))
        assertEquals(
            ProductPatch(null, null, Change.To(null), Change.Keep, Change.To(null), Change.Keep),
            assertIs<Validation.Valid<ProductPatch>>(cleared).value,
        )
        assertEquals(false, accepted(ProductRules.patch(newSlug = "BAD")))
        assertEquals(false, accepted(ProductRules.patch(versionSource = Change.To("http://example.com"))))
        assertEquals(false, accepted(ProductRules.patch(ticketCategoryId = Change.To(-4L))))
    }
}
