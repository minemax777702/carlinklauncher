package dev.carlink.launcher

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import java.util.concurrent.atomic.AtomicInteger

/** Real Android notifications used to test the listener and RemoteInput reply path. */
internal object LauncherTestNotifications {
    const val AUTO_TAG="carlink:test:auto"
    private const val MANUAL_TAG="carlink:test:manual"
    private const val CHANNEL="carlink_notification_test"
    const val REPLY_KEY="carlink_test_reply"
    const val ACTION_REPLY="dev.carlink.launcher.TEST_NOTIFICATION_REPLY"
    private val nextId=AtomicInteger(1000)

    fun canPost(context:Context):Boolean {
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Тестовые уведомления",NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null,null)
            enableVibration(false)
        })
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE &&
            (Build.VERSION.SDK_INT<33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)
    }

    fun post(context:Context,text:String,withReply:Boolean,automatic:Boolean):Boolean {
        if(!canPost(context))return false
        val id=if(automatic)1000 else nextId.incrementAndGet()
        val tag=if(automatic) AUTO_TAG else MANUAL_TAG
        val notification=builder(context,if(withReply)"Тест быстрого ответа" else "Тестовое уведомление",text)
        if(withReply){
            val intent=Intent(context,NotificationTestReplyReceiver::class.java).setAction(ACTION_REPLY)
                .putExtra("notification_id",id).putExtra("notification_tag",tag)
            val flags=PendingIntent.FLAG_UPDATE_CURRENT or if(Build.VERSION.SDK_INT>=31) PendingIntent.FLAG_MUTABLE else 0
            val pending=PendingIntent.getBroadcast(context,id,intent,flags)
            val input=RemoteInput.Builder(REPLY_KEY).setLabel("Ответ").build()
            notification.addAction(Notification.Action.Builder(Icon.createWithResource(context,android.R.drawable.ic_menu_send),"Ответить",pending)
                .addRemoteInput(input).setAllowGeneratedReplies(false).setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build())
        }
        return runCatching{context.getSystemService(NotificationManager::class.java).notify(tag,id,notification.build())}.isSuccess
    }

    fun cancelAutomatic(context:Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(AUTO_TAG,1000) }
    }

    fun confirm(context:Context,id:Int,tag:String,reply:String) {
        if(!canPost(context))return
        runCatching{
            context.getSystemService(NotificationManager::class.java).notify(tag,id,
                builder(context,"Тест: ответ получен",reply).setOnlyAlertOnce(true).build())
        }
    }

    private fun builder(context:Context,title:String,text:String)=Notification.Builder(context,CHANNEL)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title).setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setTimeoutAfter(30_000L)
        .setAutoCancel(true)
}

class NotificationTestReplyReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action!=LauncherTestNotifications.ACTION_REPLY)return
        val reply=RemoteInput.getResultsFromIntent(intent)?.getCharSequence(LauncherTestNotifications.REPLY_KEY)?.toString() ?: return
        val id=intent.getIntExtra("notification_id",-1)
        val tag=intent.getStringExtra("notification_tag") ?: return
        if(id>=0)LauncherTestNotifications.confirm(context,id,tag,reply)
    }
}

class NotificationTestPermissionActivity:Activity() {
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            if(state==null)requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),91)
        }else {
            startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))
            finish()
        }
    }

    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        Toast.makeText(this,if(grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED)"Разрешение получено. Повторите тест." else "Разрешите уведомления в настройках Android.",Toast.LENGTH_LONG).show()
        finish()
    }
}
