package dev.carlink.launcher

import android.service.notification.NotificationListenerService

/** Grants MediaSessionManager access after the user enables notification access in Android settings. */
class NowPlayingService : NotificationListenerService()
