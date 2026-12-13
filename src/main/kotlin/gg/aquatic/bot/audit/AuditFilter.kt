package gg.aquatic.bot.audit

/**
 * What an audit search narrows to: the entries `/audit` shows for a member ([userId]), those about a product
 * ([productId]), and those made by one staff member ([actorId]). A member and a product cannot be asked together, and at
 * least one filter is needed, so a search never walks the whole table unfiltered.
 */
data class AuditFilter(val userId: Long? = null, val productId: Long? = null, val actorId: Long? = null) {
    init {
        require(userId != null || productId != null || actorId != null) { "an audit search needs a filter" }
        require(userId == null || productId == null) { "an audit search takes a member or a product, not both" }
    }
}
