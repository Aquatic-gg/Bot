package gg.aquatic.bot.release

import kotlin.test.Test
import kotlin.test.assertEquals

class JdaReleaseChannelTest {
    private fun data(ping: Long?, text: String = "changes") =
        JdaReleaseChannel.createData(ReleaseAnnouncement("Crates v1", text, "https://github.com/a/b/releases/tag/v1", ping))

    @Test
    fun `only the ping role of the product is allowed to be mentioned`() {
        val data = data(900L, "@everyone @here <@1> <@&2>")

        assertEquals(emptySet(), data.allowedMentions.toSet())
        assertEquals(listOf("900"), data.mentionedRoles.toList())
        assertEquals(emptyList(), data.mentionedUsers.toList())
        assertEquals("<@&900>", data.content)
    }

    @Test
    fun `without a ping role nothing can be mentioned and no content is sent`() {
        val data = data(null)

        assertEquals(emptySet(), data.allowedMentions.toSet())
        assertEquals(emptyList(), data.mentionedRoles.toList())
        assertEquals("", data.content)
    }

    @Test
    fun `the notification is not suppressed so the role is pinged`() {
        assertEquals(false, data(900L).isSuppressedNotifications)
    }

    @Test
    fun `the changelog is an embed and the release page one link button`() {
        val data = data(900L)

        assertEquals("Crates v1", data.embeds.single().title)
        assertEquals("changes", data.embeds.single().description)
        val buttons = data.components.flatMap { row -> checkNotNull(row.asActionRow()).components.map { it.asButton() } }
        assertEquals(listOf("https://github.com/a/b/releases/tag/v1"), buttons.map { it.url })
    }
}
