package gg.aquatic.bot.stats

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.config.StatsConfig
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.stats.fetch.GuardedFetcher
import gg.aquatic.bot.stats.fetch.GuardedHttpClient
import gg.aquatic.bot.stats.fetch.HostResolver
import gg.aquatic.bot.stats.fetch.HostThrottle
import gg.aquatic.bot.stats.fetch.SystemHostResolver
import gg.aquatic.bot.stats.source.BStatsSource
import gg.aquatic.bot.stats.source.BuiltByBitSource
import gg.aquatic.bot.stats.source.GitHubSource
import gg.aquatic.bot.stats.source.ModrinthSource
import gg.aquatic.bot.stats.source.SpigetSource
import io.ktor.client.HttpClient
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The product-stats feature built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once: the
 * stored numbers, the guarded fetcher with its one HTTP client, every provider, and the refresher with its job. As a
 * service it starts the refresher's worker and, at stop, closes the client.
 */
class StatsModule(
    config: StatsConfig,
    database: Database,
    catalog: ProductCatalog,
    version: String,
    retryAfterOf: (host: String, asked: Duration) -> Duration,
    clock: Clock = Clock.systemUTC(),
    private val client: HttpClient = GuardedHttpClient.create(),
    resolver: HostResolver = SystemHostResolver,
    throttle: HostThrottle = HostThrottle(),
) : Service {
    override val name = "stats"

    /** The one guarded fetcher, shared so that its per-host pacing covers every caller of a marketplace host; [retryAfterOf] reads the `Retry-After` of the hosts whose unit differs. */
    val fetcher = GuardedFetcher(
        client,
        "AquaticBot/$version (+https://github.com/Aquatic-gg/Bot)",
        resolver,
        throttle,
        retryAfterOf = retryAfterOf,
    )

    val store: StatsStore = DatabaseStatsStore(database)
    val refresher = StatsRefresher(
        products = { catalog.adminList() },
        store = store,
        markets = listOf(
            SpigetSource(fetcher),
            ModrinthSource(fetcher),
            GitHubSource(fetcher, config.githubToken),
            BuiltByBitSource(fetcher, config.builtByBitToken),
        ),
        servers = BStatsSource(fetcher),
        clock = clock,
        interval = config.refreshMinutes.minutes,
    )
    val job = StatsRefreshJob(refresher)

    override suspend fun start() = refresher.start()

    override suspend fun stop() {
        refresher.stop()
        client.close()
    }
}
