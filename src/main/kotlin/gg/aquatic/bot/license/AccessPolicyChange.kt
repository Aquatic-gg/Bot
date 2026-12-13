package gg.aquatic.bot.license

/** The outcome of [AccessPolicyStore.set]; only [Changed] recorded an audit entry. */
sealed interface AccessPolicyChange {
    data class Changed(val policy: AccessPolicy) : AccessPolicyChange

    data class Unchanged(val policy: AccessPolicy) : AccessPolicyChange

    data object MissingProduct : AccessPolicyChange

    /** [roleId] is already the role of a product or the subuser role of another product. */
    data class RoleTaken(val roleId: Long) : AccessPolicyChange
}
