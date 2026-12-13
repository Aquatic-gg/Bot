package gg.aquatic.bot.lookup

import gg.aquatic.bot.text.LineCut
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.utils.TimeFormat
import java.time.Instant

/**
 * The staff answer of `/lookup`. Lines carry ids, slugs, enum names and Discord timestamps only (no free text, so nothing
 * to escape or ping), and each section is packed into one field below Discord's limit with a count of what it left out.
 */
internal object LookupEmbed {
    private const val MAX_LINE = 200
    private const val MAX_AUDIT_IDS = 300

    fun of(profile: UserProfile): MessageEmbed {
        val builder = EmbedBuilder()
            .setTitle("Member lookup")
            .setDescription("<@${profile.userId}> `${profile.userId}`")
        builder.addField("Licenses (${profile.licenses.size})", pack(profile.licenses.map(::license)), false)
        builder.addField("Subusers on their licenses (${profile.shared.size})", pack(profile.shared.map(::grant)), false)
        builder.addField("Subuser of (${profile.received.size})", pack(profile.received.map(::grant)), false)
        builder.addField("Active punishments (${profile.punishments.size})", pack(profile.punishments.map(::punishment)), false)
        builder.addField("Recent tickets (${profile.tickets.size})", pack(profile.tickets.map(::ticket)), false)
        builder.addField("Audit", audit(profile), false)
        return builder.build()
    }

    private fun license(held: UserProfile.Held): String {
        val flags = buildList {
            add(held.status.name.lowercase())
            add(held.source.name.lowercase())
            if (held.staffSuspended) add("staff-suspended")
            add(if (held.granting) "gives access" else "no access")
        }
        val expiry = held.expiresAt?.let { "expires ${date(it)}" } ?: "never expires"
        return "#${held.licenseId} ${slug(held.product)} - ${flags.joinToString(", ")} - $expiry"
    }

    private fun grant(grant: UserProfile.Grant): String =
        "#${grant.licenseId} ${slug(grant.product)} <@${grant.memberId}> ${grant.status.name.lowercase()} since ${TimeFormat.DATE_SHORT.format(grant.since)}"

    private fun punishment(punished: UserProfile.Punished): String {
        val scope = punished.product?.let(::slug) ?: "all products"
        val until = punished.expiresAt?.let { "until ${date(it)}" } ?: "permanent"
        return "#${punished.id} ${punished.type.name.lowercase()} - $scope - since ${TimeFormat.DATE_SHORT.format(punished.createdAt)}, $until"
    }

    private fun ticket(opened: UserProfile.Opened): String {
        val thread = opened.threadId?.let { "<#$it>" } ?: "no thread"
        val closed = opened.closedAt?.let { ", closed ${TimeFormat.DATE_SHORT.format(it)}" } ?: ""
        return "#${opened.id} ${slug(opened.product)} - ${opened.status.name.lowercase()}, ${opened.priority.name.lowercase()} - " +
            "opened ${TimeFormat.DATE_SHORT.format(opened.openedAt)}$closed - $thread"
    }

    private fun slug(product: UserProfile.ProductRef): String =
        if (product.slug.isBlank()) "#${product.id}" else "`${product.slug}`"

    private fun date(at: Instant): String = "${TimeFormat.DATE_SHORT.format(at)} (${TimeFormat.RELATIVE.format(at)})"

    private fun audit(profile: UserProfile): String {
        val lines = mutableListOf("`/audit user` with user <@${profile.userId}> shows what staff did for this member.")
        if (profile.licenses.isNotEmpty()) {
            lines += "`/audit license` with id: ${licenseIds(profile.licenses)}"
        }
        lines += "This lookup is recorded in the audit log."
        return lines.joinToString("\n")
    }

    private fun licenseIds(licenses: List<UserProfile.Held>): String {
        val shown = StringBuilder()
        var count = 0
        for (held in licenses) {
            val next = (if (count == 0) "" else ", ") + held.licenseId
            if (shown.length + next.length > MAX_AUDIT_IDS) break
            shown.append(next)
            count++
        }
        return if (count == licenses.size) shown.toString() else "$shown, … and ${licenses.size - count} more"
    }

    private fun pack(lines: List<String>): String {
        if (lines.isEmpty()) return "None"
        val cut = lines.map { LineCut.cut(it, MAX_LINE) }
        val all = cut.joinToString("\n")
        if (all.length <= MessageEmbed.VALUE_MAX_LENGTH) return all
        val reserve = "\n… and ${cut.size} more".length
        val shown = StringBuilder()
        var count = 0
        for (line in cut) {
            val next = (if (count == 0) "" else "\n") + line
            if (shown.length + next.length + reserve > MessageEmbed.VALUE_MAX_LENGTH) break
            shown.append(next)
            count++
        }
        return "$shown\n… and ${cut.size - count} more"
    }
}
