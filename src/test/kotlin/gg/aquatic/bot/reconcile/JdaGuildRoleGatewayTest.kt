package gg.aquatic.bot.reconcile

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.utils.concurrent.Task
import java.util.function.Consumer
import java.util.function.Predicate
import kotlin.test.Test
import kotlin.test.assertEquals

class JdaGuildRoleGatewayTest {
    private fun member(id: Long, vararg roleIds: Long): Member = mockk<Member> {
        every { idLong } returns id
        every { roles } returns roleIds.map { roleId -> mockk<Role> { every { idLong } returns roleId } }
    }

    @Test
    fun `a member holding any one of the managed roles is selected, one holding none is not`() = runTest {
        val predicate = slot<Predicate<Member>>()
        val everyone = listOf(member(1L, 10L), member(2L, 20L), member(3L, 10L, 20L), member(4L, 30L), member(5L))
        val task = mockk<Task<List<Member>>>()
        every { task.onSuccess(any<Consumer<in List<Member>>>()) } answers {
            val found = everyone.filter { predicate.captured.test(it) }
            firstArg<Consumer<List<Member>>>().accept(found)
            task
        }
        every { task.onError(any<Consumer<in Throwable>>()) } returns task
        val guild = mockk<Guild> { every { findMembers(capture(predicate)) } returns task }

        val holders = JdaGuildRoleGateway { guild }.membersWithAnyRole(setOf(10L, 20L))

        assertEquals(setOf(1L, 2L, 3L), holders)
    }
}
