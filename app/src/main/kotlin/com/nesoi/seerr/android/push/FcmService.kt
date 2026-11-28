package com.nesoi.seerr.android.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.nesoi.seerr.android.SeerrApplication

/** Receives Firebase's callbacks: a new token, and notifications that arrive while the app is open. */
class FcmService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        // With the app closed there's nothing to tell: it registers again the next time it opens.
        (application as SeerrApplication).container.activePush?.tokenRefreshed(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        PushNotifications.show(this, message.notification?.title, message.notification?.body, message.data)
    }
}
