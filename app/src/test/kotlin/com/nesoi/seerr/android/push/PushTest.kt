package com.nesoi.seerr.android.push

import com.nesoi.seerr.android.json
import com.nesoi.seerr.android.media.MemoryPreferences
import com.nesoi.seerr.android.notifications.NotificationKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Collections

private const val TOKEN = "dQw4w9WgXcQ:APA91bHxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx-_Z"

private class FakePlatform(var allowed: Boolean = true, var token: String? = TOKEN, override val isAvailable: Boolean = true) : PushPlatform {
    override suspend fun token() = token
    override fun notificationsAllowed() = allowed
}

class PushTest {
    private val server = MockWebServer()
    private val seen = Collections.synchronizedList(mutableListOf<RecordedRequest>())
    private val platform = FakePlatform()
    private val storage = MemoryPreferences()
    private var types = NotificationKind.ALL
    private var failNext: MockResponse? = null
    private var healthy = true

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                failNext?.let { failNext = null; return it }
                val path = request.url.encodedPath
                return when {
                    path.endsWith("/health") -> if (healthy) json("""{"ok":true,"service":"seerr-push-relay"}""") else json("""{"service":"nginx"}""")
                    request.method == "PUT" -> {
                        types = Regex("\"types\":(\\d+)").find(request.body?.utf8().orEmpty())!!.groupValues[1].toInt()
                        json("""{"types":$types}""")
                    }
                    request.method == "DELETE" -> MockResponse.Builder().code(204).build()
                    else -> json("""{"ok":true,"types":$types}""")
                }
            }
        }
        server.start()
    }

    @After fun stop() = server.close()

    private val http = OkHttpClient()
    private val serverUrl = "https://seerr.example.com".toHttpUrl()

    private fun model(userId: Int = 3, discover: Boolean = true) = PushModel(
        scope = CoroutineScope(Dispatchers.Unconfined),
        platform = platform,
        storage = storage,
        serverUrl = serverUrl,
        userId = userId,
        makeClient = { RelayClient(it, { "connect.sid=abc" }, http) },
        // The mock server speaks plain http, so discovery is pointed at it directly.
        discoveryUrl = { if (discover) server.url("/push") else null },
    )

    private fun requests() = seen.map { "${it.method} ${it.url.encodedPath}" }

    @Test fun `a server's relay is found at slash push on https only`() {
        assertEquals("https://seerr.example.com/push", PushModel.discoveryUrl(serverUrl).toString())
        assertEquals("https://seerr.example.com/push", PushModel.discoveryUrl("https://seerr.example.com/".toHttpUrl()).toString())
        assertNull(PushModel.discoveryUrl("http://192.168.1.5:5055".toHttpUrl()))
    }

    @Test fun `relay addresses are https and tolerate a missing scheme`() {
        assertEquals("https://push.example.com/", PushModel.parseAddress(" push.example.com ").toString())
        for ((input, expected) in listOf("" to AddressException.Invalid::class, "http://push.example.com" to AddressException.Insecure::class, "ftp://x" to AddressException.Invalid::class)) {
            try {
                PushModel.parseAddress(input)
                fail("$input should be refused")
            } catch (error: AddressException) {
                assertEquals(expected, error::class)
            }
        }
    }

    @Test fun `turning push on registers this phone and shows the user's types`() = runBlocking {
        types = NotificationKind.MediaAvailable.bit
        val push = model()
        push.start()
        assertEquals(PushStatus.Off, push.state.value.status)
        assertEquals(server.url("/push"), push.state.value.discoveredRelay)

        push.enable()
        val state = push.state.value
        assertEquals(PushStatus.On, state.status)
        assertTrue(state.isEnabled)
        assertEquals(NotificationKind.MediaAvailable.bit, state.types)
        assertEquals(listOf("GET /push/health", "POST /push/devices"), requests())
        // Only the register call carries the session, and says it's an Android phone.
        assertNull(seen[0].headers["Cookie"])
        assertEquals("connect.sid=abc", seen[1].headers["Cookie"])
        assertEquals("""{"token":"$TOKEN","platform":"android"}""", seen[1].body?.utf8())
        assertEquals("1", storage.values["push.https://seerr.example.com/.3.enabled"])
    }

    @Test fun `without a relay on the server push cannot be turned on`() = runBlocking {
        healthy = false
        val push = model()
        push.start()
        push.enable()
        assertEquals(PushStatus.Failed, push.state.value.status)
        assertEquals(PushModel.NOT_SET_UP, push.state.value.failure)
        assertFalse(push.state.value.isEnabled)
        assertTrue(requests().none { it.startsWith("POST") })
    }

    @Test fun `a refused notification permission keeps push off`() = runBlocking {
        platform.allowed = false
        val push = model()
        push.start()
        push.enable()
        assertEquals(PushStatus.PermissionDenied, push.state.value.status)
        assertFalse(push.state.value.isEnabled)
        assertTrue(requests().none { it.startsWith("POST") })
    }

    @Test fun `turning push off takes this phone off the relay`() = runBlocking {
        val push = model()
        push.start()
        push.enable()
        push.disable()
        assertEquals(PushStatus.Off, push.state.value.status)
        assertEquals("0", storage.values["push.https://seerr.example.com/.3.enabled"])
        val delete = seen.last()
        assertEquals("DELETE", delete.method)
        assertEquals("/push/devices/${TOKEN}", delete.url.encodedPath)
    }

    @Test fun `a phone that had push on registers again at launch`() = runBlocking {
        model().apply { start(); enable() }
        seen.clear()
        val next = model()
        next.start()
        assertTrue(next.state.value.isEnabled)
        assertEquals(PushStatus.On, next.state.value.status)
        assertEquals(listOf("GET /push/health", "POST /push/devices"), requests())
    }

    @Test fun `push settings belong to one user on one server`() = runBlocking {
        model(userId = 3).apply { start(); enable() }
        val other = model(userId = 4)
        other.start()
        assertFalse(other.state.value.isEnabled)
    }

    @Test fun `choosing what to be notified about saves it, and a failure puts it back`() = runBlocking {
        val push = model()
        push.start()
        push.enable()
        push.set(NotificationKind.MediaAvailable, false)
        assertFalse(NotificationKind.MediaAvailable.isOn(push.state.value.types))
        assertEquals(types, push.state.value.types)

        failNext = json("""{"message":"Nope"}""", 500)
        push.set(NotificationKind.MediaApproved, false)
        assertTrue(NotificationKind.MediaApproved.isOn(push.state.value.types))
        assertEquals("Nope", push.state.value.preferencesError)
    }

    @Test fun `an admin's relay address is checked before it is used`() = runBlocking {
        val push = model(discover = false)
        push.start()
        push.enable("http://push.example.com")
        assertEquals(AddressException.Insecure().message, push.state.value.failure)
        assertEquals(PushStatus.Failed, push.state.value.status)

        // Nothing is registered with an address that was refused.
        assertTrue(requests().none { it.startsWith("POST") })
        assertNull(push.state.value.customRelay)
    }

    @Test fun `a new token replaces the old one on the relay`() = runBlocking {
        val push = model()
        push.start()
        push.enable()
        seen.clear()
        val fresh = "n".repeat(120)
        push.tokenRefreshed(fresh)
        // The calls run in the background.
        val deadline = System.currentTimeMillis() + 5_000
        while (seen.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(listOf("POST /push/devices", "DELETE /push/devices/${TOKEN}"), requests())
        assertTrue(seen[0].body?.utf8().orEmpty().contains(fresh))
    }

    @Test fun `the relay's errors are shown as its message, or as signed out`() = runBlocking {
        val client = RelayClient(server.url("/push"), { "connect.sid=abc" }, http)
        failNext = json("""{"message":"Your Seerr account isn't allowed to use push notifications."}""", 403)
        try { client.register(TOKEN); fail() } catch (error: RelayException.Server) {
            assertEquals(403, error.status)
            assertEquals("Your Seerr account isn't allowed to use push notifications.", error.message)
        }
        failNext = json("""{"message":"Sign in to Seerr first"}""", 401)
        try { client.preferences(); fail() } catch (_: RelayException.SignedOut) {}
        healthy = false
        try { client.checkHealth(); fail() } catch (_: RelayException.NotARelay) {}
    }

    @Test fun `the session is never sent along a redirect`() = runBlocking {
        failNext = MockResponse.Builder().code(302).addHeader("Location", "https://elsewhere.example.com/").build()
        val client = RelayClient(server.url("/push"), { "connect.sid=abc" }, http)
        try { client.preferences(); fail() } catch (error: RelayException.Server) {
            assertEquals(302, error.status)
        }
        assertEquals(1, seen.size)
    }

    @Test fun `a tapped notification opens the title or issue`() {
        fun open(vararg pairs: Pair<String, String>) = PushDestination.from(mapOf(*pairs)::get)
        assertEquals(PushDestination.Movie(603), open("mediaType" to "movie", "tmdbId" to "603"))
        assertEquals(PushDestination.Series(1399), open("mediaType" to "tv", "tmdbId" to "1399", "requestId" to "4"))
        assertEquals(PushDestination.Issue(7), open("issueId" to "7", "mediaType" to "movie", "tmdbId" to "603"))
        assertNull(open("mediaType" to "person", "tmdbId" to "1"))
        assertNull(open("notificationType" to "32"))
    }
}
