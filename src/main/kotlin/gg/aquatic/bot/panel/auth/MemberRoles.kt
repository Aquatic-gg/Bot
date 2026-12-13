package gg.aquatic.bot.panel.auth

sealed interface MemberRoles {
    data class Member(val roleIds: Set<Long>) : MemberRoles

    data object NotMember : MemberRoles

    /** Discord could not be asked; callers fail closed without ending an existing session. */
    data object Unavailable : MemberRoles
}
