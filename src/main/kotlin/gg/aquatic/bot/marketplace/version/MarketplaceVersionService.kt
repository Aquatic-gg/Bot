package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.marketplace.ListingResources
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the latest version of every listing whose marketplace has a [VersionReader] and keeps the last good value in
 * [records]. The job's pass and a staff refresh take a per-listing lock, so one listing is never read twice at once; a caller
 * that waited behind a read of the same listing uses that read instead of asking the marketplace again.
 * [onChange] runs after a pass or refresh stored something, so the public catalog is rebuilt.
 */
class MarketplaceVersionService(
    private val readers: Map<Marketplace, VersionReader>,
    private val records: VersionRecords,
    private val products: suspend () -> List<Product>,
    private val onChange: () -> Unit,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val logger = LoggerFactory.getLogger(MarketplaceVersionService::class.java)
    private val locks = ConcurrentHashMap<Pair<Long, Marketplace>, Mutex>()
    private val reads = ConcurrentHashMap<Pair<Long, Marketplace>, Int>()
    private val last = ConcurrentHashMap<Pair<Long, Marketplace>, Outcome>()

    /** Whether [marketplace] has a reader, i.e. its key is configured. */
    fun supports(marketplace: Marketplace): Boolean = marketplace in readers

    /** One pass over the active products' listings, the least recently tried first, at most [MAX_PER_PASS] reads. */
    suspend fun pass() {
        val all = products()
        val live = all.flatMap { product -> product.listings.map { product.id to it.marketplace } }.toSet()
        val stored = records.all().associateBy { it.productId to it.marketplace }
        val due = all.asSequence()
            .filter { it.status == ProductStatus.ACTIVE }
            .flatMap { product -> product.listings.asSequence().map { product to it } }
            .filter { (_, listing) -> listing.marketplace in readers }
            .mapNotNull { (product, listing) -> ListingResources.idOf(listing)?.let { Target(product, listing.marketplace, it) } }
            .sortedBy { stored[it.key]?.attemptedAt }
            .take(MAX_PER_PASS)
            .toList()
        val paused = mutableSetOf<Marketplace>()
        var changed = false
        for (target in due) {
            if (target.marketplace in paused) continue
            val outcome = readOne(target)
            if (outcome == Outcome.RATE_LIMITED) paused += target.marketplace
            if (outcome == Outcome.STORED) changed = true
        }
        if (records.prune(live) > 0) changed = true
        locks.keys.removeIf { it !in live && locks[it]?.isLocked != true }
        reads.keys.removeIf { it !in live }
        last.keys.removeIf { it !in live }
        if (changed) onChange()
    }

    /**
     * Reads the listing of [slug] on [marketplace] now, unless a read of it is running, in which case the outcome of that read
     * is reported. An archived product is as unknown here as it is to the poll pass.
     */
    suspend fun refresh(slug: String, marketplace: Marketplace): RefreshResult {
        val product = products().firstOrNull { it.slug == slug && it.status == ProductStatus.ACTIVE } ?: return RefreshResult.UnknownProduct
        val listing = product.listings.firstOrNull { it.marketplace == marketplace } ?: return RefreshResult.NoListing
        if (marketplace !in readers) return RefreshResult.Unavailable
        val id = ListingResources.idOf(listing) ?: return RefreshResult.NoListing
        val target = Target(product, marketplace, id)
        val before = records.all().firstOrNull { it.productId == target.key.first && it.marketplace == marketplace }
        val outcome = readOne(target)
        val after = records.all().firstOrNull { it.productId == target.key.first && it.marketplace == marketplace }
        if (outcome == Outcome.STORED) onChange()
        if (outcome == Outcome.STORE_FAILED) return RefreshResult.StoreFailed
        val result = when (outcome) {
            Outcome.RATE_LIMITED -> RefreshResult.Done.Outcome.RATE_LIMITED
            Outcome.STORED, Outcome.DROPPED, Outcome.SKIPPED, Outcome.STORE_FAILED ->
                if (after?.failure != null) RefreshResult.Done.Outcome.FAILED
                else if (after != null && same(before, after)) RefreshResult.Done.Outcome.UNCHANGED
                else RefreshResult.Done.Outcome.UPDATED
        }
        return RefreshResult.Done(result, after)
    }

    private fun same(before: MarketplaceVersion?, after: MarketplaceVersion) = before != null &&
        before.resourceId == after.resourceId && before.version == after.version && before.releasedAt == after.releasedAt

    private suspend fun readOne(target: Target): Outcome {
        val key = target.key
        val seen = reads[key] ?: 0
        return locks.computeIfAbsent(key) { Mutex() }.withLock {
            if ((reads[key] ?: 0) > seen) return@withLock last[key] ?: Outcome.SKIPPED
            val outcome = readAndStore(target)
            last[key] = outcome
            outcome
        }
    }

    private suspend fun readAndStore(target: Target): Outcome {
        val read = try {
            checkNotNull(readers[target.marketplace]).latest(target.resourceId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Reading the {} version of {} failed: {}", target.marketplace, target.product.slug, failure.javaClass.simpleName)
            VersionRead.Failed("unavailable")
        }
        reads.merge(target.key, 1) { old, one -> old + one }
        return when (read) {
            is VersionRead.RateLimited -> {
                logger.warn("{} asked to wait {} before the next version read, skipping the rest of this pass", target.marketplace, read.wait)
                Outcome.RATE_LIMITED
            }
            is VersionRead.Failed -> {
                logger.warn("No {} version for {}: {}", target.marketplace, target.product.slug, read.code)
                store(target, read)
            }
            is VersionRead.Found -> store(target, read)
        }
    }

    /** A failing write costs this listing's value for the pass, never the listings after it. */
    private suspend fun store(target: Target, read: VersionRead): Outcome = try {
        if (records.record(target.key.first, target.marketplace, target.resourceId, read, clock.instant())) Outcome.STORED else Outcome.DROPPED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logger.warn("Storing the {} version of {} failed: {}", target.marketplace, target.product.slug, failure.javaClass.simpleName)
        Outcome.STORE_FAILED
    }

    private enum class Outcome { STORED, DROPPED, SKIPPED, RATE_LIMITED, STORE_FAILED }

    private class Target(val product: Product, val marketplace: Marketplace, val resourceId: String) {
        val key: Pair<Long, Marketplace> = product.id to marketplace
    }

    private companion object {
        const val MAX_PER_PASS = 200
    }
}
