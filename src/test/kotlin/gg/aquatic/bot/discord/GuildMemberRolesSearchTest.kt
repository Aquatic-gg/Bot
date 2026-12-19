package gg.aquatic.bot.discord

import gg.aquatic.bot.staff.DirectoryMember
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.utils.concurrent.Task
import java.util.function.Consumer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GuildMemberRolesSearchTest {
    private val guild = mockk<Guild>()

    private fun member(id: Long, username: String, global: String?, nick: String?): Member {
        val account = mockk<User> {
            every { name } returns username
            every { globalName } returns global
        }
        return mockk {
            every { idLong } returns id
            every { user } returns account
            every { nickname } returns nick
            every { effectiveName } returns (nick ?: global ?: username)
            every { effectiveAvatarUrl } returns "https://cdn.example/$id.png"
        }
    }

    private fun answerWith(settle: (Consumer<List<Member>>, Consumer<Throwable>) -> Unit) {
        every { guild.retrieveMembersByPrefix(any(), any()) } answers {
            val task = mockk<Task<List<Member>>>(relaxed = true)
            var success: Consumer<List<Member>>? = null
            var failure: Consumer<Throwable>? = null
            fun settleWhenBoth() {
                settle(success ?: return, failure ?: return)
            }
            every { task.onSuccess(any()) } answers { success = firstArg(); settleWhenBoth(); task }
            every { task.onError(any()) } answers { failure = firstArg(); settleWhenBoth(); task }
            justRun { task.cancel() }
            task
        }
    }

    @Test
    fun `a member matching none of username, global name and nickname is dropped and the card carries name and avatar`() = runTest {
        val members = listOf(
            member(1, "alice", null, null),
            member(2, "x", "Alina", null),
            member(3, "y", null, "ALIBABA"),
            member(4, "bob", "Bobby", "Rob"),
        )
        answerWith { success, _ -> success.accept(members) }

        val found = GuildMemberRoles.search(guild, "ali", 100)

        assertEquals(
            listOf(
                DirectoryMember(1, "alice", "https://cdn.example/1.png"),
                DirectoryMember(2, "Alina", "https://cdn.example/2.png"),
                DirectoryMember(3, "ALIBABA", "https://cdn.example/3.png"),
            ),
            found,
        )
    }

    @Test
    fun `a failing search is null, not an empty list`() = runTest {
        answerWith { _, failure -> failure.accept(IllegalStateException("gateway down")) }

        assertNull(GuildMemberRoles.search(guild, "ali", 100))
    }

    @Test
    fun `a search that never answers is null after the bound`() = runTest {
        answerWith { _, _ -> }

        assertNull(GuildMemberRoles.search(guild, "ali", 100))
        assertEquals(GuildMemberRoles.TIMEOUT.inWholeMilliseconds, testScheduler.currentTime)
    }

    @Test
    fun `without a guild the directory cannot search and knows no cards`() = runTest {
        val directory = JdaMemberDirectory { null }

        assertNull(directory.search("ali", 100))
        assertEquals(emptyMap(), directory.cards(setOf(1L)))
    }
}
