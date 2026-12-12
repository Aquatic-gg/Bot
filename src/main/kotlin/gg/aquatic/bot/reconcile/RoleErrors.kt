package gg.aquatic.bot.reconcile

import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.PermissionException
import net.dv8tion.jda.api.requests.ErrorResponse

/** Maps what JDA throws for a role change to a [RoleChangeResult]. */
internal object RoleErrors {
    fun map(failure: Throwable): RoleChangeResult = when {
        failure is ErrorResponseException -> when (failure.errorResponse) {
            ErrorResponse.UNKNOWN_MEMBER, ErrorResponse.UNKNOWN_USER -> RoleChangeResult.NotMember
            ErrorResponse.MISSING_PERMISSIONS, ErrorResponse.MISSING_ACCESS -> RoleChangeResult.Denied("Discord refused: ${failure.errorResponse.name}")
            else -> RoleChangeResult.Failed("Discord answered ${failure.errorResponse.name} (${failure.errorCode})")
        }
        failure is PermissionException -> RoleChangeResult.Denied(failure.javaClass.simpleName)
        else -> RoleChangeResult.Failed(failure.javaClass.simpleName)
    }
}
