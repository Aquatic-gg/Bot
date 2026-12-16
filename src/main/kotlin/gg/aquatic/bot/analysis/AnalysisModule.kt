package gg.aquatic.bot.analysis

import gg.aquatic.bot.analysis.config.ConfigValidator
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.product.ProductCatalog
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout

/** The private command is available even when the ticket feature is off. */
class AnalysisModule(guildId: Long, catalog: ProductCatalog) : Service {
    override val name: String = "analysis"

    private val client = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 3_000
            requestTimeoutMillis = 5_000
        }
    }
    val fetcher = TextFetcher(client)
    val validator = ConfigValidator()
    val command = ValidateCommand(guildId, catalog::publicProducts, fetcher::fetch, validator::validate)

    override suspend fun start() = Unit

    override suspend fun stop() {
        fetcher.close()
        client.close()
    }
}
