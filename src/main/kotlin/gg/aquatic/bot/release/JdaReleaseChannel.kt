package gg.aquatic.bot.release

import dev.minn.jda.ktx.coroutines.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData

/**
 * [ReleaseChannel] over JDA. No mention type is allowed except the one role named by the announcement, so neither
 * `@everyone`, `@here`, a user nor any other role in the changelog can ping, whatever the text says. [guild] is read per
 * call because the connection is made after the application is composed.
 */
class JdaReleaseChannel(
    val channelId: Long,
    private val guild: () -> Guild?,
) : ReleaseChannel {
    override suspend fun available(): Boolean = guild()?.getTextChannelById(channelId) != null

    override suspend fun problems(): List<String> {
        val current = guild() ?: return listOf("the bot is not connected to the guild")
        val channel = current.getTextChannelById(channelId) ?: return listOf("the release channel $channelId is not a text channel the bot can see")
        return REQUIRED.filterNot { current.selfMember.hasPermission(channel, it) }.map { "missing ${it.getName()} on the release channel" }
    }

    override suspend fun post(announcement: ReleaseAnnouncement): Long {
        val current = guild() ?: throw ReleaseChannelUnavailable("The bot is not connected to the guild")
        val channel: TextChannel = current.getTextChannelById(channelId)
            ?: throw ReleaseChannelUnavailable("The release channel $channelId is not available")
        return channel.sendMessage(createData(announcement)).await().idLong
    }

    internal companion object {
        const val COLOR = 0x38A169

        val REQUIRED = listOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)

        fun createData(announcement: ReleaseAnnouncement): MessageCreateData {
            val embed = EmbedBuilder().setTitle(announcement.title).setDescription(announcement.description).setColor(COLOR).build()
            val builder = MessageCreateBuilder().setEmbeds(embed).setAllowedMentions(emptySet())
            announcement.pingRoleId?.let { role ->
                builder.setContent("<@&$role>")
                builder.mentionRoles(role.toString())
            }
            announcement.url?.let { builder.setComponents(ActionRow.of(Button.link(it, "Release notes"))) }
            return builder.build()
        }
    }
}
