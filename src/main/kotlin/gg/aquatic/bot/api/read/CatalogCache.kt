package gg.aquatic.bot.api.read

import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import java.time.Clock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The rendered public catalog, kept for [ttlMillis] and dropped by [invalidate]. A load that started before an
 * invalidation never ends up in the cache, so a write is never hidden behind data read just before it.
 */
class CatalogCache(
    private val clock: Clock,
    private val ttlMillis: Long = TTL_MILLIS,
    private val load: suspend () -> List<ProductView>,
) {
    class Entry(val body: ByteArray, val etag: String)

    class Rendered(val list: Entry, val bySlug: Map<String, Entry>)

    private class Stored(val rendered: Rendered, val loadedAt: Long, val generation: Long)

    private val stored = AtomicReference<Stored?>(null)
    private val generation = AtomicLong()

    suspend fun get(): Rendered {
        stored.get()?.let { if (it.generation == generation.get() && clock.millis() - it.loadedAt < ttlMillis) return it.rendered }
        val startedAt = generation.get()
        val loadedAt = clock.millis()
        val rendered = render(load().filter { it.status == ProductStatus.ACTIVE })
        val fresh = Stored(rendered, loadedAt, startedAt)
        stored.set(fresh)
        // Checked after the store: an invalidation between the two removes what was just stored; until it does,
        // readers skip the render because it carries an older generation.
        if (generation.get() != startedAt) stored.compareAndSet(fresh, null)
        return rendered
    }

    fun invalidate() {
        generation.incrementAndGet()
        stored.set(null)
    }

    private fun render(views: List<ProductView>): Rendered = Rendered(
        list = entry(ProductJson.catalog(views).toString()),
        bySlug = views.associate { it.slug to entry(ProductJson.product(it).toString()) },
    )

    private fun entry(json: String): Entry {
        val body = json.toByteArray(Charsets.UTF_8)
        return Entry(body, ETags.strong(body))
    }

    companion object {
        const val TTL_MILLIS = 60_000L
    }
}
