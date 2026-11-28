package com.nesoi.seerr.android.push

import com.nesoi.seerr.android.media.PreferenceStorage
import com.nesoi.seerr.android.notifications.NotificationKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** The system side of push: whether it can work in this build, the Firebase token, and the permission. Replaced in tests. */
interface PushPlatform {
    /** False when the build has no Firebase project (no google-services.json). */
    val isAvailable: Boolean

    /** This phone's Firebase token, or null if Firebase couldn't give one. */
    suspend fun token(): String?

    /** Whether notifications may be shown (Android 13 and later ask first). */
    fun notificationsAllowed(): Boolean
}

enum class PushStatus { Off, Connecting, On, PermissionDenied, Failed }

data class PushState(
    val status: PushStatus = PushStatus.Off,
    /** The reason for [PushStatus.Failed]. */
    val failure: String? = null,
    val isEnabled: Boolean = false,
    /** An address an admin typed in, used instead of the server's own relay. */
    val customRelay: HttpUrl? = null,
    /** The relay at `<server>/push`, found on sign-in. */
    val discoveredRelay: HttpUrl? = null,
    val isDiscovering: Boolean = false,
    /** The notification types the relay sends this user. */
    val types: Int = NotificationKind.ALL,
    val preferencesError: String? = null,
    val relayError: String? = null,
) {
    /** The relay in use: an admin's address, or else the server's own. */
    val relay: HttpUrl? get() = customRelay ?: discoveredRelay
}

/**
 * Push notifications on this phone, delivered by a Seerr push relay: turning them on and off, finding
 * the relay, and which events the user wants. Settings are kept per server and user, so signing in as
 * someone else never reuses a relay address that was typed for them.
 */
class PushModel(
    private val scope: CoroutineScope,
    private val platform: PushPlatform,
    private val storage: PreferenceStorage,
    private val serverUrl: HttpUrl,
    userId: Int,
    private val makeClient: (HttpUrl) -> RelayClient,
    private val discoveryUrl: (HttpUrl) -> HttpUrl? = Companion::discoveryUrl,
) {
    private val _state = MutableStateFlow(PushState())
    val state: StateFlow<PushState> = _state.asStateFlow()

    private val prefix = "push.$serverUrl.$userId"
    private var token: String? = null
    private var isSignedIn = false

    val isAvailable: Boolean get() = platform.isAvailable

    private val client: RelayClient? get() = _state.value.relay?.let(makeClient)

    /** On sign-in and launch: looks for the server's relay, then registers again, since tokens can change. */
    suspend fun start() {
        isSignedIn = true
        val enabled = storage.read("$prefix.enabled") == "1"
        val custom = storage.read("$prefix.relay")?.takeIf { it.isNotEmpty() }?.let { runCatching { parseAddress(it) }.getOrNull() }
        _state.update { it.copy(isEnabled = enabled, customRelay = custom) }
        discoverRelay()
        connect()
    }

    /** Looks again for the server's relay if sign-in didn't find one, in case the admin has set it up since. */
    suspend fun rediscoverIfNeeded() {
        val current = _state.value
        if (isSignedIn && current.discoveredRelay == null && !current.isDiscovering) discoverRelay()
    }

    private suspend fun discoverRelay() {
        _state.update { it.copy(discoveredRelay = null) }
        val candidate = discoveryUrl(serverUrl) ?: return
        _state.update { it.copy(isDiscovering = true) }
        val found = try {
            makeClient(candidate).checkHealth()
            candidate
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        _state.update { it.copy(isDiscovering = false, discoveredRelay = found) }
    }

    /**
     * Checks the relay, then registers this phone. An admin can pass their own relay's address;
     * otherwise the server's own is used. Ask for the notification permission first.
     */
    suspend fun enable(relayAddress: String? = null) {
        val relay = try {
            checkedRelay(relayAddress) { _state.update { it.copy(status = PushStatus.Connecting) } }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { it.copy(status = PushStatus.Failed, failure = message(error)) }
            return
        }
        setCustomRelay(relay.url.takeIf { relay.isCustom })
        if (!platform.notificationsAllowed()) {
            _state.update { it.copy(status = PushStatus.PermissionDenied) }
            return
        }
        _state.update { it.copy(isEnabled = true) }
        storage.write("$prefix.enabled", "1")
        connect()
    }

    /** Moves this phone to another relay while push is on. An empty address means the server's own. */
    suspend fun changeRelay(address: String) {
        if (!_state.value.isEnabled) return
        _state.update { it.copy(relayError = null) }
        val relay = try {
            checkedRelay(address)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { it.copy(relayError = message(error)) }
            return
        }
        val previous = _state.value.relay
        if (relay.url != previous) forget()
        setCustomRelay(relay.url.takeIf { relay.isCustom })
        if (_state.value.relay != previous) connect()
    }

    private class CheckedRelay(val url: HttpUrl, val isCustom: Boolean)

    /** The relay an address names, once it has answered. An empty address means the server's own. */
    private suspend fun checkedRelay(address: String?, onCheck: () -> Unit = {}): CheckedRelay {
        val custom = address?.trim().orEmpty()
        if (custom.isEmpty()) {
            if (_state.value.discoveredRelay == null) discoverRelay()
            return CheckedRelay(_state.value.discoveredRelay ?: throw IOException(NOT_SET_UP), isCustom = false)
        }
        val url = parseAddress(custom)
        onCheck()
        makeClient(url).checkHealth()
        return CheckedRelay(url, isCustom = true)
    }

    private suspend fun setCustomRelay(url: HttpUrl?) {
        _state.update { it.copy(customRelay = url) }
        storage.write("$prefix.relay", url?.toString().orEmpty())
    }

    suspend fun disable() {
        _state.update { it.copy(isEnabled = false, status = PushStatus.Off) }
        storage.write("$prefix.enabled", "0")
        forget()
    }

    /** Stops pushes for this user. Call while the session is still valid. */
    suspend fun signingOut() {
        isSignedIn = false
        if (_state.value.isEnabled) {
            _state.update { it.copy(status = PushStatus.Off) }
            forget()
        }
    }

    /** Firebase handed out a new token: tell the relay, replacing the old one. */
    fun tokenRefreshed(newToken: String) {
        val old = token
        token = newToken
        if (!_state.value.isEnabled || !isSignedIn || old == newToken) return
        scope.launch {
            try {
                client?.register(newToken)
                if (old != null) runCatching { client?.unregister(old) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The next launch registers again.
            }
        }
    }

    /** Takes this phone off the relay. Failing is fine: the relay drops tokens that stop working. */
    private suspend fun forget() {
        val current = token ?: platform.token() ?: return
        try {
            client?.unregister(current)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }

    private suspend fun connect() {
        val current = _state.value
        if (!current.isEnabled || !isSignedIn) return
        if (current.relay == null) {
            _state.update { it.copy(status = PushStatus.Failed, failure = NOT_SET_UP) }
            return
        }
        if (!platform.notificationsAllowed()) {
            _state.update { it.copy(status = PushStatus.PermissionDenied) }
            return
        }
        _state.update { it.copy(status = PushStatus.Connecting) }
        val fresh = platform.token()
        if (fresh == null) {
            _state.update { it.copy(status = PushStatus.Failed, failure = "Couldn't register this phone for push notifications. Check your connection and try again.") }
            return
        }
        token = fresh
        try {
            val types = client!!.register(fresh)
            _state.update { it.copy(status = PushStatus.On, types = types) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { it.copy(status = PushStatus.Failed, failure = message(error)) }
        }
    }

    /** Turns one kind of notification on or off. */
    suspend fun set(kind: NotificationKind, isOn: Boolean) {
        val relay = client ?: return
        val previous = _state.value.types
        val wanted = if (isOn) previous or kind.bit else previous and kind.bit.inv()
        _state.update { it.copy(types = wanted, preferencesError = null) }
        try {
            val saved = relay.setPreferences(wanted)
            _state.update { it.copy(types = saved) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { it.copy(types = previous, preferencesError = message(error)) }
        }
    }

    companion object {
        const val NOT_SET_UP = "Push notifications aren't set up on this server. Ask your server admin."

        /** Where a server's own relay lives: `/push` on the same HTTPS site, so the session never goes anywhere new. Null for plain http servers. */
        fun discoveryUrl(server: HttpUrl): HttpUrl? =
            if (server.isHttps) server.newBuilder().addPathSegment("push").build() else null

        /** "push.example.com" becomes "https://push.example.com". Always HTTPS: every request carries the Seerr session. */
        fun parseAddress(input: String): HttpUrl {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) throw AddressException.Invalid()
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            val url = withScheme.toHttpUrlOrNull() ?: throw AddressException.Invalid()
            if (!url.isHttps) throw AddressException.Insecure()
            return url
        }

        fun message(error: Throwable): String = when (error) {
            is AddressException, is RelayException -> error.message.orEmpty()
            is IOException -> error.message?.takeIf { it == NOT_SET_UP } ?: "Couldn't reach the relay. Check the address and that it's running."
            else -> error.message ?: "Something went wrong."
        }
    }
}

sealed class AddressException(message: String) : IllegalArgumentException(message) {
    class Invalid : AddressException("Enter the relay's address, like https://push.example.com.")
    class Insecure : AddressException("Use an https:// address. Your Seerr session is sent to the relay, so it needs a secure connection.")
}
