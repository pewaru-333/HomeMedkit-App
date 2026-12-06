package ru.application.homemedkit.network.auth

import io.ktor.client.plugins.auth.AuthCircuitBreaker
import io.ktor.client.plugins.auth.AuthConfig
import io.ktor.client.plugins.auth.AuthProvider
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.auth.providers.RefreshTokensParams
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.headers
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.auth.HttpAuthHeader

fun AuthConfig.yandex(block: YandexAuthConfig.() -> Unit) {
    val config = YandexAuthConfig().apply(block)
    providers.add(
        YandexAuthProvider(
            refreshTokens = config.refreshTokens,
            loadTokens = config.loadTokens,
            sendWithoutRequestCallback = config.sendWithoutRequest,
            realm = config.realm
        )
    )
}

class YandexAuthConfig {
    var refreshTokens: suspend RefreshTokensParams.() -> BearerTokens? = { null }
    var loadTokens: suspend () -> BearerTokens? = { null }
    var sendWithoutRequest: (Url) -> Boolean = { true }
    var realm: String? = null

    fun refreshTokens(block: suspend RefreshTokensParams.() -> BearerTokens?) {
        refreshTokens = block
    }

    fun loadTokens(block: suspend () -> BearerTokens?) {
        loadTokens = block
    }
}

class YandexAuthProvider(
    private val refreshTokens: suspend RefreshTokensParams.() -> BearerTokens?,
    private val loadTokens: suspend () -> BearerTokens?,
    private val sendWithoutRequestCallback: (Url) -> Boolean = { true },
    private val realm: String?
) : AuthProvider {
    @Deprecated("Please use sendWithoutRequest function instead", level = DeprecationLevel.ERROR)
    override val sendWithoutRequest: Boolean
        get() = false

    override fun sendWithoutRequest(request: HttpRequestBuilder) = sendWithoutRequestCallback(request.url.build())

    override fun isApplicable(auth: HttpAuthHeader): Boolean {
        if (!auth.authScheme.equals("OAuth", ignoreCase = true)) return false
        return realm == null || (auth is HttpAuthHeader.Parameterized && auth.parameter("realm") == realm)
    }

    override suspend fun addRequestHeaders(request: HttpRequestBuilder, authHeader: HttpAuthHeader?) {
        if (!sendWithoutRequest(request) || request.attributes.contains(AuthCircuitBreaker)) return
        val token = loadTokens() ?: return

        request.headers {
            val tokenValue = "OAuth ${token.accessToken}"
            if (contains(HttpHeaders.Authorization)) {
                remove(HttpHeaders.Authorization)
            }

            append(HttpHeaders.Authorization, tokenValue)
        }
    }

    override suspend fun refreshToken(response: HttpResponse): Boolean {
        if (!sendWithoutRequestCallback(response.call.request.url)) return false

        val currentToken = loadTokens() ?: return false
        val params = RefreshTokensParams(response.call.client, response, currentToken)

        return refreshTokens(params) != null
    }
}