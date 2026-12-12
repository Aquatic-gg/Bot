package gg.aquatic.bot.health

data class HealthReport(val failing: List<String>) {
    val ready: Boolean get() = failing.isEmpty()
}
