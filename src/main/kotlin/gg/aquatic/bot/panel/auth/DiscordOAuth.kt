package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.config.PanelConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.prepareForm
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import net.dv8tion.jda.api.utils.data.DataObject
import java.io.IOException

/**
 * Discord's authorization-code flow with scope `identify`. The access token only lives inside [userIdOf]'s call chain:
 * it is never stored, logged or put in an exception.
 */
class DiscordOAuth(private val client: HttpClient, private val config: PanelConfig) {

    /** The authorize URL for [state]; [challenge] is the S256 PKCE challenge of the verifier kept in [LoginStates]. */
    fun authorizeUrl(state: String, challenge: String): String = URLBuilder(AUTHORIZE_URL).apply {
        parameters.append("response_type", "code")
        parameters.append("client_id", config.clientId.toString())
        parameters.append("scope", "identify")
        parameters.append("redirect_uri", config.redirectUri)
        parameters.append("state", state)
        parameters.append("code_challenge", challenge)
        parameters.append("code_challenge_method", "S256")
    }.buildString()

    /** Exchanges the authorization [code] with the PKCE [verifier] and returns the id of the Discord user it belongs to. */
    suspend fun userIdOf(code: String, verifier: String): Long = userId(exchange(code, verifier))

    suspend fun exchange(code: String, verifier: String): String {
        val form = parameters {
            append("grant_type", "authorization_code")
            append("code", code)
            append("code_verifier", verifier)
            append("redirect_uri", config.redirectUri)
            append("client_id", config.clientId.toString())
            append("client_secret", config.clientSecret)
        }
        val json = guarded {
            client.prepareForm(TOKEN_URL, form) { header(HttpHeaders.Accept, "application/json") }
                .execute(::readJson)
        }
        val token = json.getString("access_token", null)
        if (token.isNullOrBlank() || token.length > MAX_TOKEN_LENGTH) throw DiscordOAuthException(null, "no access token")
        return token
    }

    suspend fun userId(accessToken: String): Long {
        val json = guarded {
            client.prepareGet(ME_URL) {
                header(HttpHeaders.Authorization, "Bearer $accessToken")
                header(HttpHeaders.Accept, "application/json")
            }.execute(::readJson)
        }
        val id = json.getString("id", null)?.toLongOrNull()
        if (id == null || id <= 0) throw DiscordOAuthException(null, "no user id")
        return id
    }

    private suspend fun readJson(response: HttpResponse): DataObject {
        val status = response.status
        if (!status.isSuccess()) throw DiscordOAuthException(status.value, "request rejected")
        val bytes = response.bodyAsChannel().readRemaining(MAX_BODY_BYTES + 1L).readByteArray()
        if (bytes.size > MAX_BODY_BYTES) throw DiscordOAuthException(status.value, "response too large")
        return DataObject.fromJson(bytes)
    }

    // Parse and transport failures drop their cause: both can quote the response.
    private suspend fun <T> guarded(block: suspend () -> T): T = try {
        block()
    } catch (failure: DiscordOAuthException) {
        throw failure
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: IOException) {
        throw DiscordOAuthException(null, "transport failure (${failure.javaClass.simpleName})")
    } catch (_: RuntimeException) {
        throw DiscordOAuthException(null, "malformed response")
    }

    private companion object {
        const val AUTHORIZE_URL = "https://discord.com/oauth2/authorize"
        const val TOKEN_URL = "https://discord.com/api/oauth2/token"
        const val ME_URL = "https://discord.com/api/v10/users/@me"
        const val MAX_BODY_BYTES = 64 * 1024
        const val MAX_TOKEN_LENGTH = 2048
    }
}
