package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.product.Marketplace
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class ReviewFeedRendererTest {
    private val renderer = ReviewFeedRenderer()

    private fun review(stars: Int = 3, text: String = "Works well", reviewer: String = "987654") =
        MarketplaceReview("4242", "77", reviewer, stars, text, Instant.EPOCH)

    private fun render(review: MarketplaceReview = review(), url: String? = "https://builtbybit.com/resources/77", verified: Boolean = false) =
        renderer.render(review, Marketplace.BUILTBYBIT, "Aquatic Crates", url, verified)

    @Test
    fun `the title shows the stars and the product`() {
        assertEquals("★★★☆☆ Aquatic Crates", render().title)
        assertEquals("★★★★★ Aquatic Crates", render(review(stars = 5)).title)
        assertEquals("★☆☆☆☆ Aquatic Crates", render(review(stars = 1)).title)
    }

    @Test
    fun `the footer holds the public review id and never the reviewer`() {
        val card = render()

        assertEquals("Aquatic reviews · BuiltByBit #4242", card.footer)
        assertFalse(listOf(card.title, card.description, card.footer, card.linkUrl.orEmpty()).any { it.contains("987654") })
    }

    @Test
    fun `an empty review says there is no text`() {
        assertEquals("No text.", render(review(text = " \n ")).description)
    }

    @Test
    fun `review text is cleaned and cut`() {
        val card = render(review(text = "hi @everyone " + "z".repeat(5000)))

        assertEquals(3500, card.description.length)
        assertEquals("hi @​everyone z", card.description.take(15))
    }

    @Test
    fun `only an https listing becomes a link`() {
        assertEquals("https://builtbybit.com/resources/77", render().linkUrl)
        assertNull(render(url = "http://builtbybit.com/resources/77").linkUrl)
        assertNull(render(url = "javascript:alert(1)").linkUrl)
        assertNull(render(url = "https://builtbybit.com/" + "a".repeat(600)).linkUrl)
        assertNull(render(url = null).linkUrl)
    }

    @Test
    fun `the badge changes the hash so a granted or lost badge edits the message`() {
        assertNotEquals(render(verified = false).hash, render(verified = true).hash)
        assertEquals(render(verified = true).hash, render(verified = true).hash)
    }

    @Test
    fun `edited text changes the hash`() {
        assertNotEquals(render().hash, render(review(text = "Works great")).hash)
    }
}
