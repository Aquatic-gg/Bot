package gg.aquatic.bot.reconcile

import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.requests.ErrorResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RoleErrorsTest {
    private fun discord(response: ErrorResponse): ErrorResponseException {
        val failure = mockk<ErrorResponseException>()
        every { failure.errorResponse } returns response
        every { failure.errorCode } returns response.code
        return failure
    }

    @Test
    fun `an unknown member or user means the member left`() {
        assertEquals(RoleChangeResult.NotMember, RoleErrors.map(discord(ErrorResponse.UNKNOWN_MEMBER)))
        assertEquals(RoleChangeResult.NotMember, RoleErrors.map(discord(ErrorResponse.UNKNOWN_USER)))
    }

    @Test
    fun `missing permissions and hierarchy refusals are denials`() {
        assertIs<RoleChangeResult.Denied>(RoleErrors.map(discord(ErrorResponse.MISSING_PERMISSIONS)))
        assertIs<RoleChangeResult.Denied>(RoleErrors.map(discord(ErrorResponse.MISSING_ACCESS)))
        assertIs<RoleChangeResult.Denied>(RoleErrors.map(mockk<InsufficientPermissionException>()))
    }

    @Test
    fun `any other failure is reported without its message`() {
        val unknownRole = RoleErrors.map(discord(ErrorResponse.UNKNOWN_ROLE))
        assertIs<RoleChangeResult.Failed>(unknownRole)
        assertEquals("Discord answered UNKNOWN_ROLE (10011)", unknownRole.detail)

        val other = RoleErrors.map(IllegalStateException("token=secret-sentinel"))
        assertEquals(RoleChangeResult.Failed("IllegalStateException"), other)
    }
}
