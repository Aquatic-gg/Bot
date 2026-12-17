package gg.aquatic.bot.paste

import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.command.ButtonHandler
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.privacy.MemberOperations
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PasteModule(guildId: Long, fetcher: TextFetcher, operations: MemberOperations) : Service {
    override val name = "paste"
    private val drafts = PasteDrafts()
    private val client = HttpClient(CIO) {
        install(HttpTimeout) {
            connectTimeoutMillis = 3_000
            requestTimeoutMillis = 5_000
        }
    }
    private val publisher = PastePublisher(client)
    private val handler = PasteCommand(guildId, operations, drafts, fetcher::fetchComplete, publisher::publish)
    val command: SlashCommand = handler
    val buttons: ButtonHandler = handler
    private var cleanup: Job? = null

    fun erase(userId: Long) = drafts.erase(userId)

    override suspend fun start() {
        cleanup = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                delay(5_000L)
                drafts.purge()
            }
        }
    }

    override suspend fun stop() {
        drafts.close()
        cleanup?.cancelAndJoin()
        publisher.close()
        client.close()
    }
}
