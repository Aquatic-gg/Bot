package gg.aquatic.bot.api.read

import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import java.time.Clock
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

    private class Stored(val rendered: Rendered, val loadedAt: Long)

    /** The generation and the render move together, so a store can be conditional on the generation it started under. */
    private class State(val generation: Long, val stored: Stored?)

    private val state = AtomicReference(State(0, null))

    suspend fun get(): Rendered {
        val before = state.get()
        before.stored?.let { if (clock.millis() - it.loadedAt < ttlMillis) return it.rendered }
        val loadedAt = clock.millis()
        val rendered = render(load().filter { it.status == ProductStatus.ACTIVE })
        // Fails when an invalidation (or another load) replaced the state meanwhile: the render is then returned to
        // this caller only.
        state.compareAndSet(before, State(before.generation, Stored(rendered, loadedAt)))
        return rendered
    }

    fun invalidate() {
        state.updateAndGet { State(it.generation + 1, null) }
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
