package com.nesoi.seerr.android.push

import com.nesoi.seerr.android.core.net.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Why the relay didn't do what was asked, in words for the person using the app. */
sealed class RelayException(message: String) : IOException(message) {
    class NotARelay : RelayException("That address isn't a Seerr push relay.")
    class SignedOut : RelayException("The relay couldn't confirm your Seerr session. Sign in again.")
    class Server(val status: Int, message: String?) : RelayException(message ?: "The relay returned an error ($status).")
}

/**
 * Talks to the Seerr push relay, which turns Seerr's webhook into pushes. It signs in with the
 * user's Seerr session cookie, which the relay checks with Seerr, and sends nothing else.
 */
class RelayClient(
    val baseUrl: HttpUrl,
    /** The `Cookie` header that signs in to Seerr, or null when there is no session. */
    private val sessionCookie: () -> String?,
    http: OkHttpClient = OkHttpClient(),
) {
    // No cookie jar of its own, and no redirects: the Seerr session only ever goes to the address asked for.
    private val http = http.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    /** Checks that the address is a relay. */
    suspend fun checkHealth() {
        val body = send("GET", listOf("health"), authenticated = false)
        val service = runCatching { Json.parseToJsonElement(body).jsonObject["service"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (service != "seerr-push-relay") throw RelayException.NotARelay()
    }

    /** Registers this phone for the signed-in user. Returns their notification types. */
    suspend fun register(token: String): Int =
        types(send("POST", listOf("devices"), buildJsonObject { put("token", token); put("platform", "android") }.toString()))

    suspend fun unregister(token: String) {
        send("DELETE", listOf("devices", token))
    }

    suspend fun preferences(): Int = types(send("GET", listOf("me", "preferences")))

    suspend fun setPreferences(types: Int): Int =
        types(send("PUT", listOf("me", "preferences"), buildJsonObject { put("types", types) }.toString()))

    private fun types(body: String): Int =
        Json.parseToJsonElement(body).jsonObject["types"]?.jsonPrimitive?.intOrNull ?: throw RelayException.NotARelay()

    private suspend fun send(method: String, path: List<String>, body: String? = null, authenticated: Boolean = true): String {
        // One segment at a time, so a token's colon is encoded once and the relay reads it back as sent.
        val url = baseUrl.newBuilder().apply { path.forEach(::addPathSegment) }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            if (authenticated) sessionCookie()?.let { header("Cookie", it) }
            method(method, body?.toRequestBody("application/json".toMediaType()) ?: if (method == "GET" || method == "DELETE") null else "".toRequestBody())
        }.build()
        http.newCall(request).await().use { response ->
            val text = response.body.string()
            return when (response.code) {
                in 200..299 -> text
                401 -> throw RelayException.SignedOut()
                else -> throw RelayException.Server(response.code, message(text))
            }
        }
    }

    private fun message(body: String): String? =
        runCatching { Json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull }.getOrNull()
}
