package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.config.PanelConfig
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.testkit.FakeDiscord
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"

class DiscordOAuthTest {
    private val config = PanelConfig(
        baseUrl = "https://panel.example",
        clientId = 42L,
        clientSecret = "s3cr3t-value",
        rolePermissions = mapOf(10L to setOf(Permission.DASHBOARD_VIEW)),
    )

    private fun ApplicationTestBuilder.withDiscord(discord: FakeDiscord): DiscordOAuth {
        externalServices { hosts("https://discord.com") { discord.install(this) } }
        return DiscordOAuth(createClient { }, config)
    }

    @Test
    fun `the code is exchanged and the user id read from the token's owner`() = testApplication {
        val discord = FakeDiscord()
        val oauth = withDiscord(discord)

        val userId = oauth.userIdOf("code-abc", VERIFIER)

        assertEquals(123L, userId)
        val form = discord.lastTokenForm.get()
        assertEquals("authorization_code", form?.get("grant_type"))
        assertEquals("code-abc", form?.get("code"))
        assertEquals(VERIFIER, form?.get("code_verifier"))
        assertEquals("https://panel.example/panel/auth/callback", form?.get("redirect_uri"))
        assertEquals("Bearer tok-1", discord.lastAuthorization.get())
    }

    @Test
    fun `a rejected token request names the status and never the code`() = testApplication {
        val discord = FakeDiscord().apply {
            tokenStatus = HttpStatusCode.Unauthorized
            tokenBody = """{"error":"invalid_grant","detail":"code-abc"}"""
        }
        val oauth = withDiscord(discord)

        val failure = assertFailsWith<DiscordOAuthException> { oauth.exchange("code-abc", VERIFIER) }

        assertEquals(401, failure.status)
        assertFalse("code-abc" in failure.message.orEmpty())
        assertFalse(VERIFIER in failure.message.orEmpty())
        assertEquals(0, discord.meCalls.get())
    }

    @Test
    fun `a non-numeric user id is refused`() = testApplication {
        val discord = FakeDiscord().apply { meBody = """{"id":"abc"}""" }
        val oauth = withDiscord(discord)

        assertFailsWith<DiscordOAuthException> { oauth.userIdOf("code", VERIFIER) }
    }

    @Test
    fun `a body that is not json is refused without quoting it`() = testApplication {
        val discord = FakeDiscord().apply { tokenBody = "<html>tok-leak</html>" }
        val oauth = withDiscord(discord)

        val failure = assertFailsWith<DiscordOAuthException> { oauth.exchange("code", VERIFIER) }

        assertFalse("tok-leak" in failure.message.orEmpty())
    }

    @Test
    fun `a body over 64 KiB is refused`() = testApplication {
        val discord = FakeDiscord().apply { tokenBody = """{"access_token":"${"a".repeat(70 * 1024)}"}""" }
        val oauth = withDiscord(discord)

        assertFailsWith<DiscordOAuthException> { oauth.exchange("code", VERIFIER) }
    }

    @Test
    fun `the authorize url carries the S256 challenge of the verifier`() = testApplication {
        val oauth = withDiscord(FakeDiscord())
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(VERIFIER.toByteArray(Charsets.US_ASCII)))

        val url = Url(oauth.authorizeUrl("state-1", challenge))

        assertEquals(challenge, url.parameters["code_challenge"])
        assertEquals("S256", url.parameters["code_challenge_method"])
        assertFalse(VERIFIER in url.toString())
    }

    @Test
    fun `the authorize url carries the identify scope, the redirect uri and the state`() = testApplication {
        val oauth = withDiscord(FakeDiscord())

        val url = oauth.authorizeUrl("state-1", "challenge-1")

        assertTrue(url.startsWith("https://discord.com/oauth2/authorize?"))
        assertTrue("scope=identify" in url)
        assertTrue("state=state-1" in url)
        assertTrue("client_id=42" in url)
        assertTrue("redirect_uri=https%3A%2F%2Fpanel.example%2Fpanel%2Fauth%2Fcallback" in url)
    }
}
