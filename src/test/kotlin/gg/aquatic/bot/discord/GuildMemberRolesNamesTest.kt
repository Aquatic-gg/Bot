package gg.aquatic.bot.discord

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.utils.concurrent.Task
import java.util.function.Consumer
import kotlin.test.Test
import kotlin.test.assertEquals

class GuildMemberRolesNamesTest {
    private val guild = mockk<Guild>()
    private val asked = mutableListOf<List<Long>>()

    private fun member(id: Long): Member = mockk {
        every { idLong } returns id
        every { effectiveName } returns "name-$id"
        every { effectiveAvatarUrl } returns "https://cdn.example/$id.png"
    }

    private fun task(settle: (Consumer<List<Member>>, Consumer<Throwable>) -> Unit): Task<List<Member>> {
        val task = mockk<Task<List<Member>>>(relaxed = true)
        var success: Consumer<List<Member>>? = null
        var failure: Consumer<Throwable>? = null
        fun settleWhenBoth() {
            val onSuccess = success ?: return
            val onFailure = failure ?: return
            settle(onSuccess, onFailure)
        }
        every { task.onSuccess(any()) } answers { success = firstArg(); settleWhenBoth(); task }
        every { task.onError(any()) } answers { failure = firstArg(); settleWhenBoth(); task }
        justRun { task.cancel() }
        return task
    }

    private fun answerWith(settle: (List<Long>, Consumer<List<Member>>, Consumer<Throwable>) -> Unit) {
        every { guild.retrieveMembersByIds(any<Boolean>(), *anyLongVararg()) } answers {
            val ids = args.drop(1).flatMap { if (it is LongArray) it.toList() else listOf(it as Long) }
            asked += ids
            task { success, failure -> settle(ids, success, failure) }
        }
    }

    @Test
    fun `ids are asked in chunks of one hundred and the answers are merged by id`() = runTest {
        answerWith { ids, success, _ -> success.accept(ids.filter { it % 2 == 0L }.map(::member)) }

        val names = GuildMemberRoles.names(guild, (1L..250L).toSet())

        assertEquals(listOf(100, 100, 50), asked.map { it.size })
        assertEquals((1L..250L).toList(), asked.flatten())
        assertEquals((2L..250L step 2).associateWith { "name-$it" }, names)
    }

    @Test
    fun `a failing request gives no names`() = runTest {
        answerWith { _, _, failure -> failure.accept(IllegalStateException("gateway down")) }

        assertEquals(emptyMap(), GuildMemberRoles.names(guild, setOf(1L, 2L)))
    }

    @Test
    fun `a request that never answers gives no names after the bound`() = runTest {
        answerWith { _, _, _ -> }

        val names = GuildMemberRoles.names(guild, setOf(1L))

        assertEquals(emptyMap(), names)
        assertEquals(GuildMemberRoles.TIMEOUT.inWholeMilliseconds, testScheduler.currentTime)
    }
}
