package gg.aquatic.bot.reconcile

import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Periodically reconciles every license holder and every member holding a managed role, which also reverts manual role edits. */
class RoleReconcileJob(private val reconciler: RoleReconciler, intervalMinutes: Int) : ScheduledJob {
    override val name: String = "role-reconcile"
    override val initialDelay: Duration = 1.minutes
    override val interval: Duration = intervalMinutes.minutes

    override suspend fun run() = reconciler.fullPass()
}
