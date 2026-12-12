package gg.aquatic.bot.persistence

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.health.HealthProbe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase
import org.jetbrains.exposed.v1.jdbc.transactions.transaction as exposedTransaction

/**
 * The only door to Postgres. JDBC blocks, so every [transaction] runs on a dispatcher as wide as the pool:
 * callers on JDA or Ktor threads never hold a connection; a caller waits for a free slot only as a suspended coroutine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Database(private val config: BotConfig) : Service {
    override val name: String = "database"
    override val stopTimeout: Duration = 1.seconds

    private val logger = LoggerFactory.getLogger(Database::class.java)
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(config.poolSize)

    private var dataSource: HikariDataSource? = null
    private var exposed: ExposedDatabase? = null

    /** Opens the pool and migrates; any failure closes the pool again, because a failed start is never stopped. */
    override suspend fun start() {
        withContext(dispatcher) {
            val pool = HikariDataSource(hikariConfig())
            try {
                val connected = ExposedDatabase.connect(pool)
                val result = Migrations.migrate(connected)
                logger.info("Database ready, {} migration(s) applied", result.applied.size)
                dataSource = pool
                exposed = connected
            } catch (failure: Throwable) {
                pool.close()
                throw failure
            }
        }
    }

    /** Closing the pool blocks while connections are in use, so it runs interruptibly and the stop limit can release the caller. */
    override suspend fun stop() {
        val database = exposed
        val pool = dataSource
        exposed = null
        dataSource = null
        runInterruptible(Dispatchers.IO) {
            database?.let(TransactionManager::closeAndUnregister)
            pool?.close()
        }
    }

    /** The block is not suspending on purpose: a suspension inside would free the thread while the connection stays held. */
    suspend fun <T> transaction(block: JdbcTransaction.() -> T): T = withContext(dispatcher) { inTransaction(block) }

    /**
     * Cancelling the probe interrupts a wait for a connection; a statement already running is not interrupted and
     * holds its thread and connection until the driver or the pool gives up. The caller is released at its deadline.
     */
    val probe: HealthProbe = HealthProbe {
        runInterruptible(dispatcher) { inTransaction { exec("SELECT 1") { it.next() && it.getInt(1) == 1 } == true } }
    }

    private fun <T> inTransaction(block: JdbcTransaction.() -> T): T {
        val database = checkNotNull(exposed) { "The database is not started" }
        return exposedTransaction(database) { block() }
    }

    /** `socketTimeout` is pgjdbc's read timeout in seconds: without it a hung server blocks a pooled thread forever. */
    internal fun hikariConfig() = HikariConfig().apply {
        jdbcUrl = config.databaseUrl
        username = config.databaseUser
        password = config.databasePassword
        maximumPoolSize = config.poolSize
        poolName = "bot-db"
        connectionTimeout = CONNECTION_TIMEOUT_MILLIS
        addDataSourceProperty("socketTimeout", config.databaseSocketTimeoutSeconds.toString())
    }

    private companion object {
        const val CONNECTION_TIMEOUT_MILLIS = 10_000L
    }
}
