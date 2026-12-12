package gg.aquatic.bot.panel.web

import gg.aquatic.bot.panel.session.StaffSession
import io.ktor.server.application.ApplicationCall

/**
 * Finds the session of a call. When there is none (or it has just ended, or Discord could not confirm the roles) the
 * gate has already answered the call and returns null; the caller must then do nothing more. With [recheckRoles] false
 * the roles are not re-asked of Discord, so the call still works while Discord is down (logout).
 */
fun interface SessionGate {
    suspend fun resolve(call: ApplicationCall, recheckRoles: Boolean): StaffSession?
}
