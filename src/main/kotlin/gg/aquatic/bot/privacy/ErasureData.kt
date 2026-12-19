package gg.aquatic.bot.privacy

import gg.aquatic.bot.subuser.SubuserService
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.time.OffsetDateTime

/** Runs under the confirmation transaction's write locks. No Discord or marketplace IO inside this boundary. */
internal class ErasureData(private val tx: JdbcTransaction, userId: Long) {
    private val member = LongColumnType() to userId
    // Exposed mutates nullability on raw SQL parameters. Never pass a schema column's shared type.
    private val author = VarCharColumnType(64) to ErasureCutoffTable.authorKey(userId)

    fun hasOpenCases(at: OffsetDateTime): Boolean {
        val time = JavaOffsetDateTimeColumnType()
        val args = listOf(
            member, time to at, member, member, time to at.minus(SubuserService.INVITE_LIFETIME),
            member, member, author, member,
        )
        return checkNotNull(
            tx.exec(
                """
                SELECT EXISTS (
                    SELECT 1 FROM licenses l LEFT JOIN product_access_policy p ON p.product_id = l.product_id
                    WHERE l.holder_discord_id = ? AND l.status = 'ACTIVE'
                    AND (l.expires_at IS NULL OR l.expires_at + make_interval(hours => coalesce(p.grace_hours, 0)) > ?)
                ) OR EXISTS (
                    SELECT 1 FROM subuser_grants g JOIN licenses l ON g.license_id = l.id
                    WHERE (l.holder_discord_id = ? OR g.subuser_discord_id = ?)
                    AND (g.status = 'ACTIVE' OR (g.status = 'PENDING' AND g.invited_at > ?))
                ) OR EXISTS (
                    SELECT 1 FROM verification_reviews WHERE user_discord_id = ? AND status = 'PENDING'
                ) OR EXISTS (
                    SELECT 1 FROM tickets t JOIN subjects s ON s.id = t.opener_subject
                    WHERE s.discord_user_id = ? AND (t.status <> 'CLOSED' OR t.transcript_state = 'PENDING')
                ) OR EXISTS (
                    SELECT 1 FROM tickets t JOIN ticket_transcript_parts p ON p.ticket_id = t.id
                    WHERE p.author_key = ? AND t.transcript_state = 'PENDING'
                ) OR EXISTS (
                    SELECT 1 FROM marketplace_purchases m JOIN licenses l ON m.license_id = l.id
                    WHERE l.holder_discord_id = ? AND m.state = 'REFUNDED' AND m.blacklisted_at IS NULL
                )
                """.trimIndent(),
                args,
            ) { rows -> rows.next() && rows.getBoolean(1) },
        )
    }

    fun erase(subject: Long, at: OffsetDateTime) {
        // Preserve the one-claim invariant even across the two different verification paths.
        tx.exec(
            """
            INSERT INTO erased_payments (digest)
            SELECT encode(sha256(convert_to(marketplace || ':' || payment_ref, 'UTF8')), 'hex') FROM (
                SELECT marketplace, payment_ref FROM verification_reviews
                WHERE user_discord_id = ? AND status = 'APPROVED' AND payment_ref IS NOT NULL
                UNION
                SELECT m.marketplace, m.payment_ref FROM marketplace_purchases m JOIN licenses l ON m.license_id = l.id
                WHERE l.holder_discord_id = ?
            ) claims ON CONFLICT DO NOTHING
            """.trimIndent(),
            listOf(member, member),
        )
        tx.exec("DELETE FROM verification_reviews WHERE user_discord_id = ?", listOf(member))
        tx.exec("UPDATE verification_reviews SET decided_by = NULL WHERE decided_by = ?", listOf(member))
        tx.exec(
            "DELETE FROM marketplace_purchases m USING licenses l WHERE m.license_id = l.id AND l.holder_discord_id = ?",
            listOf(member),
        )
        // An expired invitation is still PENDING in storage until answered or replaced. It consumed no swap quota.
        tx.exec(
            """
            DELETE FROM subuser_grants g USING licenses l WHERE l.id = g.license_id
            AND (g.subuser_discord_id = ? OR l.holder_discord_id = ?) AND g.status = 'PENDING'
            """.trimIndent(),
            listOf(member, member),
        )
        tx.exec("UPDATE subuser_grants SET subuser_discord_id = NULL WHERE subuser_discord_id = ?", listOf(member))
        tx.exec("UPDATE licenses SET holder_discord_id = NULL WHERE holder_discord_id = ?", listOf(member))
        tx.exec("DELETE FROM asset_unlock_grants WHERE member_discord_id = ?", listOf(member))
        tx.exec("DELETE FROM asset_downloads WHERE member_discord_id = ?", listOf(member))
        tx.exec("DELETE FROM asset_review_checks WHERE member_discord_id = ?", listOf(member))
        erasePunishments(subject, at)
    }

    private fun erasePunishments(subject: Long, at: OffsetDateTime) {
        // Expiry takes effect before the sweep removes payment blocks. Drop the dependent rows first.
        val inactive = "user_discord_id = ? AND (ended_at IS NOT NULL OR type = 'WARN' OR expires_at <= ?)"
        val args = listOf(member, JavaOffsetDateTimeColumnType() to at)
        tx.exec("DELETE FROM blacklisted_payments WHERE punishment_id IN (SELECT id FROM punishments WHERE $inactive)", args)
        tx.exec("DELETE FROM punishments WHERE $inactive", args)
        // Ongoing enforcement keeps its original audit target even through repeated erasure.
        tx.exec(
            "UPDATE punishments SET erased_subject = ? WHERE user_discord_id = ? AND erased_subject IS NULL",
            listOf(LongColumnType() to subject, member),
        )
    }
}
