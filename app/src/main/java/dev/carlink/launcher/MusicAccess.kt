package dev.carlink.launcher

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context

internal object MusicAccess {
    const val MUSIC = "ru.yandex.music"

    fun mediaAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(
            ComponentName(context, NowPlayingService::class.java))
}
