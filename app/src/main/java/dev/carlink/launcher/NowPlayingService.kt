package dev.carlink.launcher

import android.app.KeyguardManager
import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/** Navigation hints and transient notifications; no notification history is persisted. */
class NowPlayingService : NotificationListenerService() {
    private val navigation = linkedMapOf<String, NavigationHint>()
    private val activeFingerprints = mutableMapOf<String, Int>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        navigation.clear()
        activeFingerprints.clear()
        replyTargets.clear()
        connected=true
        activeNotifications.orEmpty().forEach { sbn ->
            update(sbn)
            activeFingerprints[sbn.key] = fingerprint(sbn.notification)
        }
        publish()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        update(sbn)
        publish()
        if (sbn.packageName == "ru.dublgis.dgismobile" || sbn.packageName == "ru.yandex.music") return

        val notification = sbn.notification
        val reply = findReply(notification,sbn.postTime)
        if(reply==null) replyTargets.remove(sbn.key) else replyTargets[sbn.key]=reply
        val signature = fingerprint(notification)
        val previous = activeFingerprints.put(sbn.key, signature)
        if (previous == signature || (previous != null && sbn.isOngoing)) return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (!getSharedPreferences("appearance", MODE_PRIVATE).getBoolean("notification_banners", true)) return
        if (bannerListeners.isEmpty()) return
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (locked && notification.visibility == Notification.VISIBILITY_SECRET) return
        val app = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val sensitive = notification.visibility != Notification.VISIBILITY_PUBLIC
        val visible = if (locked && sensitive) notification.publicVersion else notification
        val text = visible?.let(::notificationText)
        val banner = Banner(
            key = sbn.key,
            packageName = sbn.packageName,
            app = app,
            title = text?.title?.ifBlank { "Новое уведомление" } ?: "Новое уведомление",
            detail = text?.detail.orEmpty(),
            sensitive = sensitive,
            secret = notification.visibility == Notification.VISIBILITY_SECRET,
            createdAt = SystemClock.elapsedRealtime(),
            canReply = reply != null,
            replyVersion = sbn.postTime,
            automaticTest = sbn.packageName==packageName && sbn.tag==LauncherTestNotifications.AUTO_TAG
        )
        bannerListeners.toList().forEach { it(banner) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        activeFingerprints.remove(sbn.key)
        replyTargets.remove(sbn.key)
        if (navigation.remove(sbn.key) != null) publish()
    }

    override fun onListenerDisconnected() {
        navigation.clear()
        activeFingerprints.clear()
        replyTargets.clear()
        connected=false
        hint = null
        bannerListeners.toList().forEach { it(null) }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        navigation.clear()
        activeFingerprints.clear()
        replyTargets.clear()
        connected=false
        hint = null
        bannerListeners.toList().forEach { it(null) }
        super.onDestroy()
    }

    private fun update(sbn: StatusBarNotification) {
        if (sbn.packageName != "ru.dublgis.dgismobile") return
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

    private fun notificationText(notification: Notification): BannerText {
        val extras = notification.extras
        val message = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)?.messages?.lastOrNull()
        }.getOrNull()
        val title = message?.person?.name?.toString()?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val detail = message?.text?.toString()?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString(" · ").orEmpty()
        return BannerText(title.take(160), detail.take(400), message?.timestamp ?: 0L)
    }

    private fun fingerprint(notification: Notification): Int {
        val text = notificationText(notification)
        return text.hashCode()
    }

    private fun findReply(notification:Notification,version:Long):ReplyTarget? {
        for(action in notification.actions.orEmpty().sortedByDescending{it.semanticAction==Notification.Action.SEMANTIC_ACTION_REPLY}){
            if(action.semanticAction!=Notification.Action.SEMANTIC_ACTION_REPLY && action.semanticAction!=Notification.Action.SEMANTIC_ACTION_NONE)continue
            val pending=action.actionIntent ?: continue
            val input=action.remoteInputs.orEmpty().firstOrNull{it.allowFreeFormInput} ?: continue
            val requiresUnlock=android.os.Build.VERSION.SDK_INT>=31 && action.isAuthenticationRequired
            return ReplyTarget(pending,input,version,requiresUnlock)
        }
        return null
    }

    private fun publish() { hint = navigation.values.maxByOrNull { it.time } }

    private data class BannerText(val title: String, val detail: String, val messageTime: Long)
    data class NavigationHint(val title: String, val detail: String, val time: Long)
    data class Banner(
        val key: String,
        val packageName: String,
        val app: String,
        val title: String,
        val detail: String,
        val sensitive: Boolean,
        val secret: Boolean,
        val createdAt: Long,
        val canReply: Boolean = false,
        val replyVersion: Long = 0L,
        val automaticTest: Boolean = false
    )

    private data class ReplyTarget(val pending:android.app.PendingIntent,val input:android.app.RemoteInput,val version:Long,val requiresUnlock:Boolean)

    companion object {
        @Volatile var hint: NavigationHint? = null
            private set
        private val bannerListeners = linkedSetOf<(Banner?) -> Unit>()
        private val replyTargets=mutableMapOf<String,ReplyTarget>()
        var connected=false
            private set

        fun canSendReply(context:android.content.Context,banner:Banner):Boolean {
            val target=replyTargets[banner.key] ?: return false
            val locked=context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked==true
            return connected && target.version==banner.replyVersion && (!locked || (!banner.sensitive && !target.requiresUnlock))
        }

        fun sendReply(context:android.content.Context,banner:Banner,text:String):Boolean {
            if(!canSendReply(context,banner))return false
            val target=replyTargets[banner.key] ?: return false
            return runCatching {
                val intent=android.content.Intent()
                val results=android.os.Bundle().apply{putCharSequence(target.input.resultKey,text)}
                android.app.RemoteInput.addResultsToIntent(arrayOf(target.input),intent,results)
                android.app.RemoteInput.setResultsSource(intent,android.app.RemoteInput.SOURCE_CHOICE)
                target.pending.send(context,0,intent)
            }.isSuccess
        }

        fun addBannerListener(listener: (Banner?) -> Unit) { bannerListeners.add(listener) }
        fun removeBannerListener(listener: (Banner?) -> Unit) { bannerListeners.remove(listener) }
    }
}

