package com.nesoi.seerr.android.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nesoi.seerr.android.MainActivity
import com.nesoi.seerr.android.R

/** Shows push notifications that arrive while the app is open (Firebase shows the others itself) and sets up their channel. */
object PushNotifications {
    /** Also named in the manifest, so Firebase's own notifications use it. */
    const val CHANNEL_ID = "seerr_updates"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.push_channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.push_channel_description)
            },
        )
    }

    /** Shows [title] and [body]; tapping opens the app with [data], which `MainActivity` turns into a destination. */
    fun show(context: Context, title: String?, body: String?, data: Map<String, String>) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
        ) return
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply { data.forEach { (key, value) -> putExtra(key, value) } }
        val tag = data["requestId"]?.let { "request-$it-${data["notificationType"]}" }
        val id = tag?.hashCode() ?: System.currentTimeMillis().toInt()
        val intent = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_seerr)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(intent)
            .build()
        NotificationManagerCompat.from(context).notify(tag, 0, notification)
    }
}
