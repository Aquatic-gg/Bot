package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.config.BuiltByBitOAuth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class BuiltByBitOAuthClientTest {
    private val config = BuiltByBitOAuth("id", "secret", "https://example.org/oauth/builtbybit/callback")

    @Test
    fun `an oversized exchange cannot initiate a member lookup`() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            respond("""{"access_token":"sample","padding":"${"a".repeat(65536)}"}""")
        }
        BuiltByBitOAuthClient(config, HttpClient(engine)).use { api ->
            assertNull(api.identify("code", 123))
        }
    }

    @Test
    fun `only the linked Discord member can use the verified buyer`() = runTest {
        var discord = "\"123\""
        val engine = MockEngine { request ->
            when (request.method) {
                HttpMethod.Post -> {
                    assertEquals("https://api.builtbybit.com/oauth2/token", request.url.toString())
                    assertEquals("Basic aWQ6c2VjcmV0", request.headers["Authorization"])
                    respond("""{"access_token":"sample"}""")
                }
                else -> {
                    assertEquals("https://api.builtbybit.com/v2/members/self", request.url.toString())
                    assertEquals("Bearer sample", request.headers["Authorization"])
                    respond("""{"result":"success","data":{"self":{"user_id":7,"discord_id":$discord}}}""")
                }
            }
        }
        BuiltByBitOAuthClient(config, HttpClient(engine)).use { api ->
            val url = Url(api.authorize("sample"))
            assertEquals("members.self", url.parameters["scope"])
            assertEquals("code", url.parameters["response_type"])
            assertEquals(config.redirect, url.parameters["redirect_uri"])
            assertFalse("secret" in url.toString())
            assertEquals(7L, api.identify("code", 123)?.buyer)
            assertNull(api.identify("code", 124))
            discord = "123"
            assertNull(api.identify("code", 123))
            discord = "null"
            assertNull(api.identify("code", 123))
        }
    }
}
