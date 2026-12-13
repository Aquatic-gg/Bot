package gg.aquatic.bot.punishment

import gg.aquatic.bot.expiry.ExpirySweep
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Ends the punishments whose expiry has passed. The roles they withheld return through the reconcile each lapse asks
 * for, for the user and the subusers of the user's licenses, so nothing depends on a staff member.
 */
class PunishmentSweep(private val store: PunishmentStore) : ExpirySweep {
    override val name: String = "punishment-lapse"

    private val logger = LoggerFactory.getLogger(PunishmentSweep::class.java)

    override suspend fun run() {
        store.dueLapses(MAX_PER_RUN).forEach { id ->
            try {
                store.lapse(id)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("The lapse of punishment {} failed, it is retried with the next run", id, failure)
            }
        }
    }

    private companion object {
        const val MAX_PER_RUN = 200
    }
}
