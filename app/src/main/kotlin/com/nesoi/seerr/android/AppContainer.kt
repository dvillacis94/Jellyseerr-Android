package com.nesoi.seerr.android

import android.content.Context
import android.os.Build
import com.nesoi.seerr.android.auth.AuthService
import com.nesoi.seerr.android.auth.DataStoreServerPreferences
import com.nesoi.seerr.android.auth.PlexAuthService
import com.nesoi.seerr.android.auth.PlexClientInfo
import com.nesoi.seerr.android.core.net.ApiClient
import com.nesoi.seerr.android.core.net.KeystoreSecureStore
import com.nesoi.seerr.android.core.net.SessionCookieJar
import com.nesoi.seerr.android.media.DataStorePreferences
import com.nesoi.seerr.android.push.FirebasePushPlatform
import com.nesoi.seerr.android.push.PushDestination
import com.nesoi.seerr.android.push.PushModel
import com.nesoi.seerr.android.push.RelayClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Everything the app shares, built once at launch and handed to whatever needs it. */
class AppContainer(private val context: Context) {
    private val cookies = SessionCookieJar(KeystoreSecureStore(context))

    private val http = OkHttpClient.Builder()
        .cookieJar(cookies)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val api = ApiClient(http, cookies)

    val filterStorage = DataStorePreferences(context)

    val authService = AuthService(api, cookies, DataStoreServerPreferences(context))

    private val pushPlatform = FirebasePushPlatform(context)

    /** The signed-in user's push settings, so Firebase's callbacks can reach them. */
    @Volatile
    var activePush: PushModel? = null
        private set

    /** Where a tapped notification wants the app to go, until the screen has opened it. */
    val pushDestination = MutableStateFlow<PushDestination?>(null)

    /** Push for a signed-in user, or null when this build has no Firebase project. */
    fun pushModel(scope: CoroutineScope, server: HttpUrl, userId: Int): PushModel? {
        if (!pushPlatform.isAvailable) return null
        // The relay gets the Seerr session cookie for the server, the way the web app sends it.
        return PushModel(scope, pushPlatform, filterStorage, server, userId, { relay -> RelayClient(relay, { cookies.sessionHeader(server) }, http) })
            .also { activePush = it }
    }

    /** Talks to plex.tv, so it never carries Seerr's cookies. */
    fun plexAuthService(clientIdentifier: String?): PlexAuthService {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        return PlexAuthService(
            client = PlexClientInfo(
                clientIdentifier = clientIdentifier ?: fallbackPlexClientIdentifier(),
                product = "Seerr Android",
                version = version,
                platform = "Android",
                device = Build.MODEL,
            ),
            http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build(),
        )
    }

    /** Only used if a server leaves `plexClientIdentifier` out of its public settings. */
    private fun fallbackPlexClientIdentifier(): String {
        val prefs = context.getSharedPreferences("plex", Context.MODE_PRIVATE)
        return prefs.getString("client_id", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("client_id", it).apply() }
    }
}
