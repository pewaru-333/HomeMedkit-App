package ru.application.homemedkit.network

import android.net.Uri
import androidx.core.net.toUri
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.content.ProgressListener
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.*
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.*
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.cio.readChannel
import io.ktor.util.network.UnresolvedAddressException
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ru.application.homemedkit.models.events.Response
import ru.application.homemedkit.network.auth.PKCEUtils
import ru.application.homemedkit.network.auth.yandex
import ru.application.homemedkit.network.models.AifaResponse
import ru.application.homemedkit.network.models.MainModel
import ru.application.homemedkit.network.models.OpenFactsResponse
import ru.application.homemedkit.network.models.toMainModel
import ru.application.homemedkit.network.models.auth.Disk
import ru.application.homemedkit.network.models.auth.FileMetadata
import ru.application.homemedkit.network.models.auth.Token
import ru.application.homemedkit.network.models.auth.UploadLink
import ru.application.homemedkit.utils.*
import ru.application.homemedkit.utils.di.Preferences
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.milliseconds

object Network {
    private const val OBFUSCATED_URL = $$"^jjfi0%%ceX_b[$Wf_$Yhfj$hk%"

    // AIFA "Banca Dati Farmaci" search, used for Italian AIC codes
    private const val AIFA_SEARCH_URL = "https://api.aifa.gov.it/aifa-bdf-eif-be/1.0.0/formadosaggio/ricerca"

    // Open Facts databases, used for non-Russian EAN-13 codes (supplements, cosmetics, other products)
    private val OPEN_FACTS_SOURCES = mapOf(
        "world.openfoodfacts.org" to "Open Food Facts",
        "world.openbeautyfacts.org" to "Open Beauty Facts",
        "world.openproductsfacts.org" to "Open Products Facts"
    )
    private const val OPEN_FACTS_FIELDS = "product_name,brands,quantity,image_front_url,ingredients_text"
    // Open Facts asks API clients to identify themselves
    private const val OPEN_FACTS_USER_AGENT = "HomeMedkit-App (https://github.com/pewaru-333/HomeMedkit-App)"

    // Returned by the medicine API for requests coming from outside Russia (geo-block)
    private val UNAVAILABLE_FOR_LEGAL_REASONS = HttpStatusCode(451, "Unavailable For Legal Reasons")

    private val defaultClient = HttpClient(Android) {
        engine {
            dispatcher = Dispatchers.IO
        }

        install(ContentNegotiation) {
            json(
                Json {
                    explicitNulls = false
                    ignoreUnknownKeys = true
                }
            )
        }
    }

    private val medicineClient = defaultClient.config {
        defaultRequest { url(shiftCipher(OBFUSCATED_URL)) }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000L
            socketTimeoutMillis = 30_000L
            requestTimeoutMillis = 45_000L
        }
    }

    private val imageClient by lazy {
        defaultClient.config {
            install(BodyProgress)
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                socketTimeoutMillis = 30_000L
                requestTimeoutMillis = 30_000L
            }
        }
    }

    private val yandexDirectClient by lazy {
        defaultClient.config {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                socketTimeoutMillis = 30_000L
                requestTimeoutMillis = 30_000L
            }
        }
    }

    private val yandexClient by lazy {
        yandexDirectClient.config {
            defaultRequest {
                url("https://cloud-api.yandex.net/v1/disk/")
            }

            install(Auth) {
                yandex {
                    sendWithoutRequest = { url ->
                        url.protocol == URLProtocol.HTTPS && url.host == "cloud-api.yandex.net"
                    }

                    loadTokens {
                        Preferences.token?.let {
                            BearerTokens(it.accessToken, it.refreshToken)
                        }
                    }

                    refreshTokens {
                        oldTokens?.refreshToken?.let { refreshToken ->
                            Yandex.refreshToken(refreshToken)?.let {
                                BearerTokens(it.accessToken, it.refreshToken)
                            }
                        }
                    }
                }
            }
        }
    }

    suspend fun getMedicine(code: String): Response {
        val scanned = Code.parse(code) ?: return Response.Error.IncorrectCode
        return getMedicine(scanned)
    }

    suspend fun getMedicine(scanned: Code): Response = try {
        when (scanned.type) {
            Code.Type.EAN_13 -> if (scanned.isRussianEan) getFromCrpt(scanned) else getFromOpenFacts(scanned)
            Code.Type.DATA_MATRIX -> getFromCrpt(scanned)
            Code.Type.AIC -> getFromAifa(scanned)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        when (e) {
            is HttpRequestTimeoutException, is IOException, is UnresolvedAddressException -> Response.Error.NetworkError(scanned.value)
            else -> Response.Error.UnknownError
        }
    }

    private suspend fun getFromCrpt(scanned: Code): Response {
        val url = shiftCipher(if (scanned.isEan13) "ceX_b[%Y^[Ya" else "l(%ceX_b[%Y^[Ya")
        val response = medicineClient.post(url) {
            contentType(ContentType.Application.Json)
            setBody(
                buildJsonObject {
                    put("code", if (scanned.isEan13) scanned.value else "{FNC1}${scanned.value}")
                    put("codeType", if (scanned.isEan13) "ean13" else "datamatrix")
                }
            )
        }

        return when (response.status) {
            HttpStatusCode.RequestTimeout, HttpStatusCode.GatewayTimeout -> Response.Error.NetworkError(scanned.value)
            HttpStatusCode.BadRequest -> Response.Error.IncorrectCode
            HttpStatusCode.NotFound -> Response.Error.CodeNotFound
            UNAVAILABLE_FOR_LEGAL_REASONS -> Response.Error.RegionUnavailable
            HttpStatusCode.OK -> {
                val model = response.body<MainModel>()
                if (model.codeFounded) Response.Success(model)
                else Response.Error.CodeNotFound
            }

            else -> Response.Error.UnknownError
        }
    }

    private suspend fun getFromAifa(scanned: Code): Response {
        // Absolute URL: overrides the default (CRPT) base URL of medicineClient
        val response = medicineClient.get(AIFA_SEARCH_URL) {
            parameter("query", scanned.value)
            parameter("spellingCorrection", false)
            parameter("page", 0)
        }

        if (response.status != HttpStatusCode.OK) return Response.Error.UnknownError

        val model = response.body<AifaResponse>().toMainModel(scanned.value) ?: return Response.Error.CodeNotFound
        return Response.Success(model)
    }

    private suspend fun getFromOpenFacts(scanned: Code): Response {
        for ((host, sourceName) in OPEN_FACTS_SOURCES) {
            val response = medicineClient.get("https://$host/api/v2/product/${scanned.value}.json") {
                parameter("fields", OPEN_FACTS_FIELDS)
                header(HttpHeaders.UserAgent, OPEN_FACTS_USER_AGENT)
            }

            when (response.status) {
                HttpStatusCode.NotFound -> continue
                HttpStatusCode.OK -> response.body<OpenFactsResponse>().toMainModel(scanned.value, sourceName)?.let { return Response.Success(it) }
                else -> return Response.Error.UnknownError
            }
        }

        return Response.Error.CodeNotFound
    }

    suspend fun getImage(dir: File, urls: List<String>, progress: IProgress?): List<String> {
        val total = urls.size
        val mutex = Mutex()

        val files = List(total) { File(dir, "${UUID.randomUUID()}_product.jpg") }
        var completed = 0
        var lastPercent = -1

        suspend fun reportBytes(received: Long, length: Long?) {
            if (length == null || length <= 0L) return
            val percent = (received.toDouble() / length * 100).toInt().coerceIn(0, 99)
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (completed == 0 && percent > lastPercent) {
                    lastPercent = percent
                    progress?.onProgress(0, total, percent)
                }
            }
        }

        val listener = if (total == 1 && progress != null) ProgressListener(::reportBytes) else null
        return try {
            progress?.onProgress(0, total, null)
            withContext(Dispatchers.IO) {
                urls.mapIndexed { index, url ->
                    async {
                        val file = files[index]
                        val name = try {
                            imageClient
                                .prepareGet(url) { onDownload(listener) }
                                .execute { response ->
                                    if (response.status != HttpStatusCode.OK) return@execute null

                                    val channel = response.bodyAsChannel()
                                    file.outputStream().use { channel.copyTo(it) }

                                    val cause = channel.closedCause
                                    if (cause != null) throw cause
                                    file.name
                                }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            file.delete()
                            null
                        }

                        if (progress != null) {
                            mutex.withLock {
                                currentCoroutineContext().ensureActive()
                                completed++
                                progress.onProgress(completed, total, if (total == 1) 100 else null)
                            }
                        }
                        name
                    }
                }.awaitAll().filterNotNull()
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    files.forEach(File::delete)
                }
            }

            throw e
        }
    }

    internal object Yandex {
        private val mutex by lazy(::Mutex)
        val authUri: Uri
            get() {
                val verifier = PKCEUtils.generateCodeVerifier()
                val challenge = PKCEUtils.generateCodeChallenger(verifier)

                Preferences.saveCodeVerifier(verifier)

                return AUTH_URL_YANDEX.toUri()
                    .buildUpon()
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("client_id", CLIENT_ID_YANDEX)
                    .appendQueryParameter("force_confirm", "yes")
                    .appendQueryParameter("code_challenge", challenge)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .build()
            }

        suspend fun getToken(code: String): Token? {
            val verifier = Preferences.codeVerifier ?: return null

            return try {
                val response = yandexDirectClient.submitForm(
                    url = TOKEN_URL_YANDEX,
                    formParameters = parameters {
                        append("grant_type", "authorization_code")
                        append("code", code)
                        append("code_verifier", verifier)
                        append("client_id", CLIENT_ID_YANDEX)
                    }
                )
                if (response.status.isSuccess()) response.body<Token>() else null
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            } finally {
                Preferences.removeCodeVerifier()
            }
        }

        suspend fun refreshToken(refreshToken: String): Token? = mutex.withLock {
            val currentToken = Preferences.token ?: return@withLock null
            if (currentToken.refreshToken != refreshToken) return@withLock currentToken

            val encoded = Base64.encode("$CLIENT_ID_YANDEX:$CLIENT_SECRET_YANDEX".encodeToByteArray())

            repeat(3) { attempt ->
                try {
                    val response = yandexDirectClient.submitForm(
                        url = TOKEN_URL_YANDEX,
                        block = { header(HttpHeaders.Authorization, "Basic $encoded") },
                        formParameters = parameters {
                            append("grant_type", "refresh_token")
                            append("refresh_token", refreshToken)
                        }
                    )

                    if (response.status.isSuccess()) {
                        val newToken = response.body<Token>()
                        withContext(Dispatchers.IO) { Preferences.saveToken(newToken) }
                        return@withLock newToken
                    } else if (response.status == HttpStatusCode.BadRequest || response.status == HttpStatusCode.Unauthorized) {
                        withContext(Dispatchers.IO) { Preferences.saveToken(Token.empty) }
                        return@withLock null
                    }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (e is CancellationException) throw e
                    if (e !is IOException || attempt == 2) {
                        return@withLock null
                    }

                    delay((1000L * (attempt + 1)).milliseconds)
                }
            }

            return@withLock null
        }

        suspend fun saveToken(token: Token) = mutex.withLock {
            withContext(Dispatchers.IO) { Preferences.saveToken(token) }
        }

        suspend fun clearToken() = saveToken(Token.empty)

        suspend fun checkConnection() = try {
            val request = yandexClient.request { method = HttpMethod.Get }

            request.status == HttpStatusCode.OK
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }

        suspend fun getAvailableSpace() = try {
            (val totalSpace, val usedSpace) = yandexClient.request { method = HttpMethod.Get }.body<Disk>()

            (totalSpace - usedSpace)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            -1L
        }

        suspend fun createFolder(path: String) = try {
            val request = yandexClient.put("resources") {
                parameter("path", path)
            }

            request.status == HttpStatusCode.Created
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }

        suspend fun getFileMetadata(path: String): FileMetadata.FileMetadataSimple? =
            getResourceMetadata(path)?.mapper()

        suspend fun getImagesMetadata(path: String = "homemeds/images"): List<FileMetadata> =
            getResourceMetadata(path)?.embedded?.items.orEmpty()

        private suspend fun getResourceMetadata(path: String): FileMetadata? {
            val response = yandexClient.get("resources") {
                parameter("path", path)
            }

            return when (response.status) {
                HttpStatusCode.OK -> response.body<FileMetadata>()
                HttpStatusCode.NotFound -> null
                else -> throw IOException()
            }
        }

        suspend fun uploadFile(path: String, file: File, overwrite: Boolean = true): Unit = withContext(Dispatchers.IO) {
            val response = yandexClient.get("resources/upload") {
                parameter("path", path)
                parameter("overwrite", overwrite)
            }
            if (response.status != HttpStatusCode.OK) {
                throw IOException()
            }

            val uploadLink = response.body<UploadLink>()
            val upload = yandexDirectClient.put(uploadLink.httpsUrl()) {
                timeout { requestTimeoutMillis = 120_000L }
                setBody(object : OutgoingContent.ReadChannelContent() {
                    override val contentType = ContentType.Application.OctetStream
                    override val contentLength = file.length()
                    override fun readFrom() = file.readChannel()
                })
            }
            if (upload.status != HttpStatusCode.Created && upload.status != HttpStatusCode.Accepted) {
                throw IOException()
            }
        }

        suspend fun downloadFile(path: String, file: File): Unit = withContext(Dispatchers.IO) {
            val response = yandexClient.get("resources/download") {
                parameter("path", path)
            }
            if (response.status != HttpStatusCode.OK) {
                throw IOException()
            }

            val downloadLink = response.body<UploadLink>()
            val target = file.absoluteFile
            val temporary = File.createTempFile("yandex-download-", ".tmp", target.parentFile)
            try {
                yandexDirectClient.prepareGet(downloadLink.httpsUrl()) {
                    timeout { requestTimeoutMillis = 120_000L }
                }.execute { fileResponse ->
                    if (fileResponse.status != HttpStatusCode.OK) {
                        throw IOException()
                    }

                    val channel = fileResponse.bodyAsChannel()
                    temporary.outputStream().use { channel.copyTo(it) }
                    channel.closedCause?.let { throw it }

                    val size = fileResponse.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (size != null && temporary.length() != size) {
                        throw IOException()
                    }
                }

                currentCoroutineContext().ensureActive()
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
        }

        private fun UploadLink.httpsUrl(): Url {
            val url = Url(href)
            if (url.protocol != URLProtocol.HTTPS) throw IOException()
            return url
        }
    }
}
