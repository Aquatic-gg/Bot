package gg.aquatic.bot.panel.session

import gg.aquatic.bot.panel.auth.LoginStates
import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class SessionSweepJob(private val store: SessionStore, private val states: LoginStates) : ScheduledJob {
    override val name = "panel-session-sweep"
    override val interval: Duration = 1.minutes

    override suspend fun run() {
        store.sweep()
        states.sweep()
    }
}
