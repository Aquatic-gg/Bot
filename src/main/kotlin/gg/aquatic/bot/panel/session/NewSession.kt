package gg.aquatic.bot.panel.session

/** [cookie] is the only copy of the secret; the store keeps just its hash. */
class NewSession(val cookie: String, val session: StaffSession) {
    override fun toString(): String = "NewSession(session=$session)"
}
