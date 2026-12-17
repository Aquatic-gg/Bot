package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.config.BuiltByBitOAuth
import gg.aquatic.bot.marketplace.ProviderResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class BuiltByBitOAuthClientTest {
    private val config = BuiltByBitOAuth("id", "secret", "https://example.org/oauth/builtbybit/callback")

    @Test
    fun `exchange repeats the authorization redirect and escapes the form once without a charset`() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("application/x-www-form-urlencoded", request.body.contentType.toString())
            assertContentEquals(
                ("grant_type=authorization_code&code=a%2Bb%2Fc%3D%26%25" +
                    "&redirect_uri=https%3A%2F%2Fexample.org%2Foauth%2Fbuiltbybit%2Fcallback").encodeToByteArray(),
                request.body.toByteArray(),
            )
            respond("{}", HttpStatusCode.BadRequest)
        }
        BuiltByBitOAuthClient(config, HttpClient(engine)).use { api ->
            assertEquals(config.redirect, Url(api.authorize("sample")).parameters["redirect_uri"])
            assertIs<ProviderResult.Failed>(api.identify("a+b/c=&%", 123))
        }
    }

    @Test
    fun `an oversized exchange cannot initiate a member lookup`() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            respond("""{"access_token":"sample","padding":"${"a".repeat(65536)}"}""")
        }
        BuiltByBitOAuthClient(config, HttpClient(engine)).use { api ->
            assertIs<ProviderResult.Failed>(api.identify("code", 123))
        }
    }

    @Test
    fun `rate limits and outages are not proof mismatches`() = runTest {
        for (stage in listOf(HttpMethod.Post, HttpMethod.Get)) {
            for (status in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.ServiceUnavailable)) {
                val engine = MockEngine { request ->
                    if (request.method == stage) respond("", status)
                    else respond("""{"access_token":"sample"}""")
                }
                BuiltByBitOAuthClient(config, HttpClient(engine)).use { api ->
                    assertIs<ProviderResult.Failed>(api.identify("code", 123))
                }
            }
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
            val result = assertIs<ProviderResult.Ok<BuiltByBitOAuthClient.Identity>>(api.identify("code", 123))
            assertEquals(7L, result.value.buyer)
            assertEquals(ProviderResult.InvalidClaim, api.identify("code", 124))
            discord = "123"
            assertEquals(ProviderResult.InvalidClaim, api.identify("code", 123))
            discord = "null"
            assertEquals(ProviderResult.InvalidClaim, api.identify("code", 123))
        }
    }
}
