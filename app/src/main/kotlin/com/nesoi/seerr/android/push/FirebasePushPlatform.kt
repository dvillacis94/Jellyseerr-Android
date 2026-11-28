package com.nesoi.seerr.android.push

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Push through Firebase Cloud Messaging. Only available in a build made with the Firebase project's google-services.json. */
class FirebasePushPlatform(private val context: Context) : PushPlatform {
    override val isAvailable: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()

    override suspend fun token(): String? {
        if (!isAvailable) return null
        return suspendCancellableCoroutine { continuation ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (continuation.isActive) continuation.resume(task.result.takeIf { task.isSuccessful })
            }
        }
    }

    override fun notificationsAllowed(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
