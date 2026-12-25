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
        if (!BannerApps.allowed(this, sbn.packageName)) return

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


object BannerApps {
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("banner_apps", 0)
    private fun migrateMaps(p: android.content.SharedPreferences) {
        if (!p.getBoolean("mapsMutedV1", false)) {
            p.edit().putBoolean("app:ru.yandex.yandexmaps", false).putBoolean("mapsMutedV1", true).apply()
        }
    }
    fun allowed(c: android.content.Context, id: String): Boolean {
        val p = prefs(c)
        migrateMaps(p)
        return p.getBoolean("app:$id", id != "ru.dublgis.dgismobile" && id != "ru.yandex.music" && p.getBoolean("new", true))
    }

    fun mount(host: android.widget.LinearLayout) {
        val c=host.context
        val p = prefs(c)
        migrateMaps(p)
        val box = android.widget.LinearLayout(c).apply { orientation = 1 }
        val search = android.widget.EditText(c).apply { hint = "Поиск приложений"; setSingleLine() }
        val system = android.widget.CheckBox(c).apply { text = "Показать системные"; isChecked = p.getBoolean("system", false) }
        val future = android.widget.CheckBox(c).apply { text = "Разрешать новые приложения"; isChecked = p.getBoolean("new", true); isEnabled = false }
        val count = android.widget.TextView(c).apply { text = "Загрузка…" }
        val buttons = android.widget.LinearLayout(c)
        val list = android.widget.ListView(c)
        val pad = (16 * c.resources.displayMetrics.density).toInt()
        box.setPadding(pad,0,pad,0)
        box.addView(search)
        box.addView(system)
        box.addView(future)
        box.addView(buttons)
        box.addView(count)
        box.addView(list, -1, 0)
        (list.layoutParams as android.widget.LinearLayout.LayoutParams).weight = 1f
        box.setBackgroundColor(0xff171f26.toInt())
        for(v in listOf<android.widget.TextView>(search,system,future,count)){
            v.setTextColor(-1)
            v.setHintTextColor(0xffbbc9da.toInt())
            v.textSize=16f
        }
        count.setPadding(0,pad/2,0,pad/2)
        host.addView(box,-1,pad*28)
        list.setOnTouchListener { v,event ->
            if(event.actionMasked==0)v.parent.requestDisallowInterceptTouchEvent(true)
            false
        }
        data class Item(val id: String, val label: String, val sys: Boolean, val info: android.content.pm.ApplicationInfo)
        val pm = c.packageManager
        LauncherWorkers.submit {
            val apps = pm.getInstalledApplications(0).filter { it.enabled }.map {
                Item(it.packageName, runCatching { it.loadLabel(pm).toString() }.getOrDefault(it.packageName),
                    (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0, it)
            }.sortedBy { it.label.lowercase() }
            val snapshot = p.all
            val allowNew = snapshot["new"] as? Boolean ?: true
            val enabledIds = HashSet<String>(apps.size)
            for (app in apps) {
                val defaultValue = allowNew && app.id != "ru.dublgis.dgismobile" && app.id != "ru.yandex.music"
                if ((snapshot["app:${app.id}"] as? Boolean) ?: defaultValue) enabledIds.add(app.id)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post ui@{
                if (!box.isAttachedToWindow || box.parent!==host) return@ui
                var rows = apps
                fun updateCount() { count.text = "Разрешено: " + enabledIds.size + " из " + apps.size }
                val iconSize = (pad * 2).coerceAtLeast(1)
                val icons = object : android.util.LruCache<String, android.graphics.Bitmap>(4 * 1024 * 1024) {
                    override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
                }
                val closed = java.util.concurrent.atomic.AtomicBoolean(false)
                val requests = java.util.WeakHashMap<android.widget.Switch, java.util.concurrent.atomic.AtomicBoolean>()
                val thread = android.os.HandlerThread("BannerIcons", android.os.Process.THREAD_PRIORITY_BACKGROUND)
                thread.start()
                val worker = android.os.Handler(thread.looper)
                box.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
                    override fun onViewAttachedToWindow(v:android.view.View){}
                    override fun onViewDetachedFromWindow(v:android.view.View){
                    closed.set(true)
                    worker.removeCallbacksAndMessages(null)
                    thread.quit()
                    icons.evictAll()
                    }
                })
                fun bindIcon(view: android.widget.Switch, item: Item) {
                    val key = item.id
                    requests.remove(view)?.set(false)
                    view.tag = key
                    fun display(bitmap: android.graphics.Bitmap?) {
                        val icon = bitmap?.let {
                            android.graphics.drawable.BitmapDrawable(c.resources, it)
                        } ?: android.graphics.drawable.ColorDrawable(0)
                        icon.setBounds(0, 0, iconSize, iconSize)
                        view.setCompoundDrawables(icon, null, null, null)
                    }
                    val cached = icons.get(key)
                    display(cached)
                    if (cached != null) return
                    val request = java.util.concurrent.atomic.AtomicBoolean(true)
                    requests.put(view, request)?.set(false)
                    worker.post {
                        if (closed.get() || !request.get()) return@post
                        val bitmap = icons.get(key) ?: runCatching {
                            val drawable = item.info.loadIcon(pm).mutate()
                            val result = android.graphics.Bitmap.createBitmap(
                                iconSize, iconSize, android.graphics.Bitmap.Config.ARGB_8888
                            )
                            drawable.setBounds(0, 0, iconSize, iconSize)
                            drawable.draw(android.graphics.Canvas(result))
                            result
                        }.getOrNull()?.also { icons.put(key, it) } ?: return@post
                        android.os.Handler(android.os.Looper.getMainLooper()).post ui@{
                            if (!closed.get() && view.tag == key) display(bitmap)
                        }
                    }
                }
                val adapter = object : android.widget.BaseAdapter() {
                    override fun getCount() = rows.size
                    override fun getItem(position: Int) = rows[position]
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, recycled: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                        val item = rows[position]
                        val toggle = recycled as? android.widget.Switch ?: android.widget.Switch(c)
                        toggle.setOnCheckedChangeListener(null)
                        toggle.setTextColor(-1)
                        toggle.minimumHeight=pad*3
                        toggle.text = item.label
                        toggle.setPadding(0,pad/2,0,pad/2)
                        toggle.compoundDrawablePadding = pad
                        bindIcon(toggle, item)
                        toggle.isChecked = item.id in enabledIds
                        toggle.setOnCheckedChangeListener { _, value ->
                            if (value) enabledIds.add(item.id) else enabledIds.remove(item.id)
                            p.edit().putBoolean("app:" + item.id,value).apply()
                            updateCount()
                        }
                        return toggle
                    }
                }
                list.adapter = adapter
                fun refresh() {
                    val q = search.text.toString().trim()
                    rows = apps.filter { (!it.sys || system.isChecked) && (it.label.contains(q,true) || it.id.contains(q,true)) }
                    adapter.notifyDataSetChanged()
                    updateCount()
                }
                system.setOnCheckedChangeListener { _, value -> p.edit().putBoolean("system",value).apply(); refresh() }
                future.isEnabled = true
                future.setOnCheckedChangeListener { _, value ->
                    val edit = p.edit()
                    apps.forEach { edit.putBoolean("app:" + it.id,it.id in enabledIds) }
                    edit.putBoolean("new",value).apply()
                }
                for (value in listOf(true,false)) {
                    val button = android.widget.Button(c)
                    button.text = if (value) "Выбрать все" else "Отключить все"
                    button.setTextColor(-1)
                    button.setBackgroundColor(0xff29435c.toInt())
                    button.isAllCaps = false
                    button.setOnClickListener {
                        val edit = p.edit()
                        enabledIds.clear()
                        apps.forEach {
                            if (value) enabledIds.add(it.id)
                            edit.putBoolean("app:" + it.id,value)
                        }
                        edit.apply()
                        refresh()
                    }
                    buttons.addView(button,android.widget.LinearLayout.LayoutParams(0,-2,1f))
                }
                search.addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
                    override fun afterTextChanged(s: android.text.Editable?) {}
                })
                refresh()
            }
        } ?: run { host.removeView(box); android.widget.Toast.makeText(c, "Повторите позже", android.widget.Toast.LENGTH_SHORT).show() }
    }
}
