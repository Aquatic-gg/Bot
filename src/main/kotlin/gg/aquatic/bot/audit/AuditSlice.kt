package gg.aquatic.bot.audit

/**
 * One page of a search, newest first. [targetUsers] maps the subject id of a USER target to its Discord id, null once
 * erased; [productSlugs] maps the id of a PRODUCT target to its slug. [nextBefore] is the id to pass as `before` for the
 * next page, null on the last one.
 */
data class AuditSlice(
    val entries: List<AuditEntry>,
    val targetUsers: Map<Long, Long?>,
    val productSlugs: Map<Long, String>,
    val nextBefore: Long?,
) {
    companion object {
        val EMPTY = AuditSlice(emptyList(), emptyMap(), emptyMap(), null)
    }
}
