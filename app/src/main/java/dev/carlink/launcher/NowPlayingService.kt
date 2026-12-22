package dev.carlink.launcher

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Only navigation notifications published by Yandex are used; no notification history is stored. */
class NowPlayingService : NotificationListenerService() {
    private val navigation = linkedMapOf<String, NavigationHint>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        navigation.clear()
        activeNotifications.orEmpty().forEach(::update)
        publish()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        update(sbn)
        publish()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (navigation.remove(sbn.key) != null) publish()
    }

    override fun onListenerDisconnected() {
        navigation.clear()
        hint = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        navigation.clear()
        hint = null
        super.onDestroy()
    }

    private fun update(sbn: StatusBarNotification) {
        if (sbn.packageName !in setOf("ru.yandex.yandexmaps", "ru.yandex.yandexnavi")) return
        val notification = sbn.notification
        if (notification.category != Notification.CATEGORY_NAVIGATION) {
            navigation.remove(sbn.key)
            return
        }
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val detail = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && detail.isBlank()) navigation.remove(sbn.key)
        else navigation[sbn.key] = NavigationHint(title, detail, sbn.postTime)
    }

    private fun publish() { hint = navigation.values.maxByOrNull { it.time } }

    data class NavigationHint(val title: String, val detail: String, val time: Long)

    companion object {
        @Volatile var hint: NavigationHint? = null
            private set
    }
}
