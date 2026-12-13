package gg.aquatic.bot.stats

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductChangeListener
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.stats.fetch.HostThrottle
import gg.aquatic.bot.stats.source.ServerStatsSource
import gg.aquatic.bot.stats.source.SourceRef
import gg.aquatic.bot.stats.source.SourceRefs
import gg.aquatic.bot.stats.source.SourceResult
import gg.aquatic.bot.stats.source.StatsSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Keeps the stored numbers of every active product fresh. A source is asked when it was never asked, when the product
 * now points at another source, or when its last attempt is older than [interval] (half of it after a failure, at
 * least 15 minutes, or what the provider asked for). A failure writes only the failure, so the last good value stays,
 * and is logged; a restart finds the stored timestamps and asks nobody who is not due. One pass runs at a time, and the
 * marketplace and bStats are independent: one failing never blanks the other.
 *
 * As a [ProductChangeListener] it only signals; the pass runs on its own worker, so a registry write never waits for HTTP.
 */
class StatsRefresher(
    private val products: suspend () -> List<Product>,
    private val store: StatsStore,
    private val markets: List<StatsSource>,
    private val servers: ServerStatsSource,
    private val clock: Clock,
    private val interval: Duration,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Service, ProductChangeListener {
    override val name = "stats-refresher"

    private val logger = LoggerFactory.getLogger(StatsRefresher::class.java)
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val pass = Mutex()
    private var worker: Job? = null

    // Guarded by [pass]: provider back-off requests and the once-only notes.
    private val blockedUntil = mutableMapOf<String, Instant>()
    private val reported = mutableSetOf<String>()
    private val failureRetry = minOf(interval, maxOf(interval / 2, MIN_FAILURE_RETRY))

    override fun changed() {
        signals.trySend(Unit)
    }

    override suspend fun start() {
        worker = scope.launch {
            for (signal in signals) {
                try {
                    refreshDue()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    logger.warn("Stats refresh after a registry change failed", failure)
                }
            }
        }
    }

    override suspend fun stop() {
        signals.close()
        scope.coroutineContext[Job]?.cancel()
        withTimeoutOrNull(STOP_GRACE) { worker?.join() }
    }

    /** One pass over the active products: asks every source that is due. */
    suspend fun refreshDue() = pass.withLock { run(force = false, only = null) }

    /** Asks the sources of one product now, due or not (the provider's own back-off still holds). */
    suspend fun refresh(productId: Long) = pass.withLock { run(force = true, only = productId) }

    /** Remembers that [tag] was released at [at], so the display leads a marketplace that lags behind. */
    suspend fun recordRelease(productId: Long, tag: String, at: Instant) {
        store.saveRelease(productId, ReleaseStats(tag.take(MAX_TAG), at))
    }

    private suspend fun run(force: Boolean, only: Long?) {
        val stored = store.all()
        for (product in products()) {
            if (product.status != ProductStatus.ACTIVE || (only != null && product.id != only)) continue
            try {
                val stats = stored[product.id] ?: ProductStats(product.id)
                refreshMarket(product, stats.market, force)
                refreshServers(product, stats.servers, force)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.warn("Stats refresh of {} failed", product.slug, failure)
            }
        }
    }

    private suspend fun refreshMarket(product: Product, stored: MarketStats, force: Boolean) {
        val ref = refOf(product)
        val source = ref?.let { wanted -> markets.firstOrNull { it.supports(wanted) } }
        if (ref == null || source == null) {
            if (product.versionSource != null && product.githubRepo == null) {
                note("unsupported:${product.id}:${product.versionSource}") {
                    logger.warn("The version source of {} is not a supported marketplace page and is not fetched", product.slug)
                }
            }
            if (stored.sourceRef != null) store.saveMarket(product.id, MarketStats())
            return
        }
        val key = "market:${product.id}"
        val now = clock.instant()
        if (!(force || due(now, stored.sourceRef == ref.key, stored.lastAttemptAt, stored.lastAttemptFailed))) return
        if (blocked(key, now)) return
        when (val result = source.fetch(ref)) {
            is SourceResult.Ok -> store.saveMarket(product.id, stored.succeeded(ref, result.value, clock.instant()))
            is SourceResult.Unavailable -> {
                store.saveMarket(product.id, stored.failed(ref, result.reason, clock.instant()))
                note("unavailable:$key:${result.reason}") { logger.info("No marketplace numbers for {}: {}", product.slug, result.reason) }
            }
            is SourceResult.Failed -> {
                store.saveMarket(product.id, stored.failed(ref, result.reason, clock.instant()))
                result.retryAfter?.let { blockedUntil[key] = clock.instant().plus(it.coerceAtMost(HostThrottle.MAX_PAUSE).toJavaDuration()) }
                logger.warn("Stats {} for {} failed: {}", "market", product.slug, result.reason)
            }
        }
    }

    private suspend fun refreshServers(product: Product, stored: ServerStats, force: Boolean) {
        val pluginId = product.bstatsPluginId
        if (pluginId == null) {
            if (stored.pluginId != null) store.saveServers(product.id, ServerStats())
            return
        }
        val key = "servers:${product.id}"
        val now = clock.instant()
        if (!(force || due(now, stored.pluginId == pluginId, stored.lastAttemptAt, stored.lastAttemptFailed))) return
        if (blocked(key, now)) return
        when (val result = servers.fetch(pluginId)) {
            is SourceResult.Ok -> store.saveServers(product.id, stored.succeeded(pluginId, result.value, clock.instant()))
            is SourceResult.Unavailable -> {
                store.saveServers(product.id, stored.failed(pluginId, result.reason, clock.instant()))
                note("unavailable:$key:${result.reason}") { logger.info("No bStats numbers for {}: {}", product.slug, result.reason) }
            }
            is SourceResult.Failed -> {
                store.saveServers(product.id, stored.failed(pluginId, result.reason, clock.instant()))
                result.retryAfter?.let { blockedUntil[key] = clock.instant().plus(it.coerceAtMost(HostThrottle.MAX_PAUSE).toJavaDuration()) }
                logger.warn("Stats {} for {} failed: {}", "servers", product.slug, result.reason)
            }
        }
    }

    private fun due(now: Instant, sameSource: Boolean, lastAttempt: Instant?, lastFailed: Boolean): Boolean {
        if (!sameSource || lastAttempt == null) return true
        val wait = if (lastFailed) failureRetry else interval
        return !now.isBefore(lastAttempt.plus(wait.toJavaDuration()))
    }

    private fun blocked(key: String, now: Instant): Boolean {
        val until = blockedUntil[key] ?: return false
        if (now.isBefore(until)) return true
        blockedUntil.remove(key)
        return false
    }

    /** The source behind a product: its version source when that is a known page, else its registry GitHub repository. */
    private fun refOf(product: Product): SourceRef? =
        SourceRefs.parse(product.versionSource) ?: product.githubRepo?.split('/', limit = 2)
            ?.takeIf { it.size == 2 }?.let { (owner, repo) -> SourceRef.GitHub(owner, repo) }

    private fun note(what: String, log: () -> Unit) {
        if (reported.size >= MAX_NOTES) reported.clear()
        if (reported.add(what)) log()
    }

    private companion object {
        const val MAX_TAG = 100
        const val MAX_NOTES = 1000
        val MIN_FAILURE_RETRY = 15.minutes
        val STOP_GRACE = 1.seconds
    }
}
