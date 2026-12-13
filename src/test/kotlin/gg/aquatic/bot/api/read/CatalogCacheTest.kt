package gg.aquatic.bot.api.read

import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogCacheTest {
    private val clock = MutableClock()

    private fun view(slug: String, status: ProductStatus = ProductStatus.ACTIVE) =
        ProductView(slug, slug.uppercase(), status, emptyList(), null, null)

    @Test
    fun `a load that started before an invalidation is not kept`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val cache = CatalogCache(clock) {
            val round = ++loads
            if (round == 1) gate.await()
            listOf(view("round$round"))
        }

        val first = async { cache.get() }
        runCurrent()
        cache.invalidate()
        gate.complete(Unit)
        first.await()

        val second = cache.get()

        assertEquals(2, loads)
        assertEquals(setOf("round2"), second.bySlug.keys)
    }

    @Test
    fun `a render of an older generation is never served to a reader that starts after the invalidation`() {
        repeat(300) { round ->
            val gate = CompletableDeferred<Unit>()
            val staleLoad = AtomicBoolean(true)
            val cache = CatalogCache(clock) {
                if (staleLoad.compareAndSet(true, false)) {
                    gate.await()
                    listOf(view("stale"))
                } else {
                    listOf(view("current"))
                }
            }
            val writer = Thread { runBlocking { cache.get() } }.also { it.start() }
            while (staleLoad.get()) Thread.onSpinWait()

            cache.invalidate()
            gate.complete(Unit)
            val seen = mutableSetOf<String>()
            repeat(200) { runBlocking { seen += cache.get().bySlug.keys } }
            writer.join()

            assertEquals(setOf("current"), seen, "round $round")
        }
    }

    @Test
    fun `a fresh entry is served without loading and expires after the ttl`() = runTest {
        var loads = 0
        val cache = CatalogCache(clock, ttlMillis = 60_000) { loads++; listOf(view("a")) }

        cache.get()
        clock.advance(Duration.ofSeconds(59))
        cache.get()
        assertEquals(1, loads)

        clock.advance(Duration.ofSeconds(2))
        cache.get()
        assertEquals(2, loads)
    }

    @Test
    fun `archived products are never rendered`() = runTest {
        val cache = CatalogCache(clock) { listOf(view("live"), view("gone", ProductStatus.ARCHIVED)) }

        val rendered = cache.get()

        assertEquals(setOf("live"), rendered.bySlug.keys)
        assertEquals(false, "gone" in rendered.list.body.decodeToString())
    }
}
