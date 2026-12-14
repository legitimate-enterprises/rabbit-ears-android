package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/**
 * The generated enums decode a value this app does not know to an unknown case. That case stands
 * for a value the server has and this app lacks, so it is never sent back.
 */
internal object OpenEnums {
    /** The unknown case of a string enum. */
    const val UNKNOWN = "unknown_default_open_api"

    /** The unknown case of an integer enum. */
    const val UNKNOWN_INT = "11184809"

    /** A request that carried an unknown case; nothing was sent. */
    class Unsent : IllegalStateException("A request carried a value this app does not know.")

    /** Whether [request]'s path, query or JSON body holds an unknown case. */
    fun carries(request: Request): Boolean {
        val url = request.url
        if (url.pathSegments.any(::unknown)) return true
        if (url.queryParameterNames.any { name -> url.queryParameterValues(name).any(::unknown) })
            return true
        val body = request.body ?: return false
        // Only a small JSON body is read, as the recorder reads one; a file or a stream is not.
        if (body.contentType()?.subtype != "json" || body.isOneShot() || body.isDuplex())
            return false
        if (body.contentLength() !in 1..ActionRecorder.LIMIT) return false
        val text = Buffer().also(body::writeTo).readUtf8()
        return try {
            carries(Serializer.kotlinxSerializationJson.parseToJsonElement(text))
        } catch (_: SerializationException) {
            false
        }
    }

    fun carries(element: JsonElement): Boolean =
        when (element) {
            is JsonPrimitive ->
                if (element.isString) element.content == UNKNOWN else element.content == UNKNOWN_INT
            is JsonArray -> element.any(::carries)
            is JsonObject -> element.values.any(::carries)
        }

    private fun unknown(text: String?) = text == UNKNOWN || text == UNKNOWN_INT

    /** Refuses a request that carries an unknown case, before it is made or recorded. */
    object Guard : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            if (carries(chain.request())) throw Unsent()
            return chain.proceed(chain.request())
        }
    }
}
