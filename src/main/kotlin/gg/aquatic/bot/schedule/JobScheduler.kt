package gg.aquatic.bot.schedule

import gg.aquatic.bot.app.Service
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Runs each job in its own loop: a fixed delay after every run, and one job failing never touches the others. */
class JobScheduler(
    private val jobs: List<ScheduledJob>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : Service {
    override val name: String = "scheduler"
    override val stopTimeout: Duration = 1.seconds

    private val logger = LoggerFactory.getLogger(JobScheduler::class.java)
    private var supervisor: Job? = null

    init {
        require(jobs.map { it.name }.toSet().size == jobs.size) { "Scheduled job names must be unique" }
        jobs.forEach { require(it.interval.isPositive()) { "Scheduled job ${it.name} needs a positive interval" } }
    }

    override suspend fun start() {
        val parent = SupervisorJob()
        val jobScope = CoroutineScope(parent + dispatcher)
        jobs.forEach { job -> jobScope.launch { loop(job) } }
        supervisor = parent
        logger.info("Scheduler started with {} job(s)", jobs.size)
    }

    override suspend fun stop() {
        supervisor?.cancelAndJoin()
        supervisor = null
    }

    private suspend fun loop(job: ScheduledJob) {
        delay(job.initialDelay)
        while (true) {
            try {
                job.run()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("Scheduled job {} failed, it runs again in {}", job.name, job.interval, failure)
            }
            delay(job.interval)
        }
    }
}
