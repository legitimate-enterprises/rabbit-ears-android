package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.apis.AuthApi
import enterprises.legitimate.rabbitears.api.apis.CollectionsApi
import enterprises.legitimate.rabbitears.api.apis.DownloadsApi
import enterprises.legitimate.rabbitears.api.apis.EventsApi
import enterprises.legitimate.rabbitears.api.apis.ItemsApi
import enterprises.legitimate.rabbitears.api.apis.LibrariesApi
import enterprises.legitimate.rabbitears.api.apis.MediaApi
import enterprises.legitimate.rabbitears.api.apis.MusicApi
import enterprises.legitimate.rabbitears.api.apis.PeopleApi
import enterprises.legitimate.rabbitears.api.apis.PlaybackApi
import enterprises.legitimate.rabbitears.api.apis.PlaylistsApi
import enterprises.legitimate.rabbitears.api.apis.ProfilesApi
import enterprises.legitimate.rabbitears.api.apis.StationsApi
import enterprises.legitimate.rabbitears.api.apis.SyncApi
import enterprises.legitimate.rabbitears.api.apis.SystemApi
import enterprises.legitimate.rabbitears.api.apis.TogetherApi
import enterprises.legitimate.rabbitears.api.apis.YoutubeApi
import enterprises.legitimate.rabbitears.api.infrastructure.ClientError
import enterprises.legitimate.rabbitears.api.infrastructure.ClientException
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.infrastructure.ServerError
import enterprises.legitimate.rabbitears.api.infrastructure.ServerException
import enterprises.legitimate.rabbitears.api.models.Error
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The generated client for one server, signed in as the device when [token] is given. Calls block,
 * so run them through [call], which reports device_locked to [onLocked] before rethrowing it.
 */
class Api(
    val endpoint: ServerEndpoint,
    val token: String?,
    /** Without the device token, for what must never carry it. */
    val base: OkHttpClient = shared,
    private val onLocked: () -> Unit = {},
    /** Told when a call finds no server: an IOException, never an answer of any status. */
    private val onUnreachable: () -> Unit = {},
) {
    /**
     * Carries the device token, for requests outside the generated client such as artwork. With a
     * token, every request to [endpoint] goes where [ServerRoute.current] says, trusted as it says.
     */
    val http: OkHttpClient =
        base
            .newBuilder()
            .apply {
                interceptors()
                    .add(
                        0,
                        Interceptor { chain ->
                            val request = chain.request()
                            val headers = authorization(request.url.toString())
                            chain.proceed(
                                if (headers.isEmpty()) request
                                else
                                    request
                                        .newBuilder()
                                        .apply { headers.forEach { (k, v) -> header(k, v) } }
                                        .build(),
                            )
                        },
                    )
                if (token != null) {
                    interceptors()
                        .add(
                            1,
                            Interceptor { chain ->
                                ServerRoute.current?.takeIf { it.key == endpoint }?.send(chain)
                                    ?: chain.proceed(chain.request())
                            },
                        )
                    sslSocketFactory(routeTrust.context.socketFactory, routeTrust)
                    hostnameVerifier(routeTrust.hosts)
                }
            }
            .build()

    /**
     * The device token's header for [url], which only this server's own origin (scheme, host and
     * port) is given. The only place the token is attached to a request.
     */
    fun authorization(url: String): Map<String, String> =
        if (token != null && endpoint.serves(url)) mapOf("Authorization" to "Bearer $token")
        else emptyMap()

    val auth by lazy { AuthApi(endpoint.api, http) }
    val collections by lazy { CollectionsApi(endpoint.api, http) }
    val downloads by lazy { DownloadsApi(endpoint.api, http) }
    val events by lazy { EventsApi(endpoint.api, http) }
    val items by lazy { ItemsApi(endpoint.api, http) }
    val libraries by lazy { LibrariesApi(endpoint.api, http) }
    val media by lazy { MediaApi(endpoint.api, http) }
    val music by lazy { MusicApi(endpoint.api, http) }
    val people by lazy { PeopleApi(endpoint.api, http) }
    val playback by lazy { PlaybackApi(endpoint.api, http) }
    val playlists by lazy { PlaylistsApi(endpoint.api, http) }
    val profiles by lazy { ProfilesApi(endpoint.api, http) }
    val stations by lazy { StationsApi(endpoint.api, http) }
    val sync by lazy { SyncApi(endpoint.api, http) }
    val system by lazy { SystemApi(endpoint.api, http) }
    val together by lazy { TogetherApi(endpoint.api, http) }
    val youtube by lazy { YoutubeApi(endpoint.api, http) }

    /**
     * Sends the queued client errors after a signed-in call succeeds; reports a signed-in answer
     * the app could not read.
     */
    suspend fun <T> call(block: Api.() -> T): T =
        try {
            withContext(Dispatchers.IO) { block() }
                .also { if (token != null) ClientErrors.shared?.send(this) }
        } catch (e: Exception) {
            if (e is IOException) onUnreachable()
            if (ApiError.from(e)?.code == "device_locked") onLocked()
            if (token != null && ClientErrors.undecoded(e)) ClientErrors.shared?.report(e)
            throw e
        }

    /**
     * The bytes at a server path, such as `/api/v2/artwork/w500/abc.jpg`, with the status; when
     * [kept], only what the disk cache holds, which answers 504 without it.
     */
    fun bytes(path: String, kept: Boolean = false): Fetched = runCatching {
        val request =
            Request.Builder()
                .url(endpoint.resolve(path))
                .apply { if (kept) cacheControl(CacheControl.FORCE_CACHE) }
                .build()
        http.newCall(request).execute().use {
            Fetched(it.code, if (it.isSuccessful) it.body.bytes() else null)
        }
    }
        .getOrDefault(Fetched(null, null))

    companion object {
        /** What every request to the server carries, set once at launch from [identity]. */
        @Volatile var clientHeaders: Map<String, String> = emptyMap()

        fun identity(appVersion: String, deviceModel: String) =
            mapOf("X-Client-Version" to appVersion, "X-Device-Model" to deviceModel)

        /** `Google Pixel 9`, but `OnePlus 12` where the model already names its maker. */
        fun deviceModel(manufacturer: String, model: String): String =
            if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"

        /** Every other client is built from this one, so each request it sends names the app. */
        val shared: OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(
                        chain
                            .request()
                            .newBuilder()
                            .apply { clientHeaders.forEach { (k, v) -> header(k, v) } }
                            .build(),
                    )
                }
                .build()

        /** The signed-in server's key where its route pins it, the platform's trust elsewhere. */
        private val routeTrust =
            PinnedTrust(
                KeyCheck { host, port, pin ->
                    ServerRoute.current?.pinFor(host, port)?.let { it == pin }
                },
            )

        fun cached(dir: File, bytes: Long = CACHE_BYTES): OkHttpClient =
            shared.newBuilder().cache(Cache(dir, bytes)).build()

        const val CACHE_BYTES = 256L * 1024 * 1024
    }
}

/** The server's shared error shape, read from a generated client exception. */
data class ApiError(
    val status: Int,
    val code: String,
    override val message: String,
    /** Seconds from a 429's Retry-After. */
    val retryAfter: Int? = null,
    /** The request fields a 400 names, each with the server's words for it. */
    val fields: Map<String, String> = emptyMap(),
    /** With off_air, when the station's next program starts. */
    val resumesAt: OffsetDateTime? = null,
) : Exception(message) {
    companion object {
        fun from(error: Throwable): ApiError? {
            val (status, body, headers) =
                when (error) {
                    is ApiError -> return error
                    is ClientException ->
                        (error.response as? ClientError<*>).let {
                            Triple(error.statusCode, it?.body as? String, it?.headers)
                        }
                    is ServerException ->
                        (error.response as? ServerError<*>).let {
                            Triple(error.statusCode, it?.body as? String, it?.headers)
                        }
                    else -> return null
                }
            val retry = headers?.entries?.firstOrNull { it.key.equals("retry-after", true) }
            val retryAfter = retry?.value?.firstOrNull()?.toIntOrNull()
            val decoded = body?.let {
                runCatching {
                    Serializer.kotlinxSerializationJson.decodeFromString(Error.serializer(), it)
                }
                    .getOrNull()
            }
            return decoded?.let {
                ApiError(
                    status,
                    it.code.value,
                    it.message,
                    retryAfter,
                    it.fields.orEmpty().associate { f -> f.field to f.message },
                    it.resumesAt,
                )
            } ?: ApiError(status, "internal", "The server answered $status.", retryAfter)
        }
    }
}
