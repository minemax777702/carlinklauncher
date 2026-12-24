package dev.carlink.launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.*
import org.json.JSONObject
import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object HuTrace {
    @Volatile private var active = false
    private var start = 0L
    private var end = 0L
    private val timeline = java.util.ArrayDeque<String>()
    private val stats = linkedMapOf<String,LongArray>()
    private val routes = JSONArrayHolder()
    private class JSONArrayHolder { var list = JSONArray() }
    @Synchronized fun sample(context: android.content.Context, label: String) {
        if (!active || routes.list.length() >= 64) return
        val row = JSONObject().put("ms",SystemClock.elapsedRealtime()-start).put("marker",label)
        runCatching {
            val audio = context.getSystemService(android.media.AudioManager::class.java)
            row.put("audioMode",audio.mode).put("musicActive",audio.isMusicActive)
            val devices = JSONArray()
            for (device in audio.getDevices(android.media.AudioManager.GET_DEVICES_ALL))
                devices.put(JSONObject().put("type",device.type).put("input",device.isSource).put("output",device.isSink))
            row.put("devices",devices)
            row.put("speechAvailable",android.speech.SpeechRecognizer.isRecognitionAvailable(context))
        }
        routes.list.put(row)
    }
    fun packet(channel:String, code:Int, size:Int) {
        if (!active) return
        synchronized(this) {
            if (!active) return
            val id = channel + ":" + code.toUInt().toString(16)
            if (stats.size >= 512 && id !in stats) return
            val now = SystemClock.elapsedRealtime()-start
            val a = stats.getOrPut(id) { longArrayOf(0,0,now,now,0) }
            a[0]++
            a[1] += size.toLong()
            a[4] = maxOf(a[4],now-a[3])
            a[3] = now
            if (a[0] <= 3 || channel.contains("Open") || channel.contains("Close")) {
                if (timeline.size >= 400) timeline.removeFirst()
                timeline.addLast("$now $id $size")
            }
        }
    }
    private fun capabilities(obj:JSONObject, depth:Int=0):JSONObject {
        val out = JSONObject()
        if (depth > 2) return out
        for (k in obj.keys().asSequence().take(64)) {
            if (!k.matches(Regex("(?i)(support|enable|audio|video|screen|display|touch|bluetooth|wifi|gps|voice|mic|hud|key|call|navi|carConfig|mode|width|height|fps|codec|status|music|tts|vr|talkie)[a-zA-Z_0-9]{0,32}"))) continue
            if (k.contains(Regex("(?i)(uuid|serial|password|token|address|number|secret|mac|phoneId)"))) continue
            val v = obj.opt(k)
            when (v) {
                is Boolean, is Number -> out.put(k,v)
                is JSONObject -> out.put(k,capabilities(v,depth+1))
                is String -> if (v.length <= 8192) {
                    if (v.trimStart().startsWith("{")) runCatching { out.put(k,capabilities(JSONObject(v),depth+1)) }
                    else if (v.matches(Regex("true|false|[0-9]{1,6}|0x[0-9a-fA-F]{1,8}"))) out.put(k,v)
                }
            }
        }
        return out
    }
    private val counts = linkedMapOf<String, Long>()
    private val details = linkedMapOf<String, JSONObject>()
    private val keys = java.util.ArrayDeque<String>()
    @Synchronized fun begin() {
        end = 0L
        stats.clear()
        timeline.clear()
        routes.list = JSONArray()
        counts.clear()
        details.clear()
        keys.clear()
        start = SystemClock.elapsedRealtime()
        active = true
    }
    @Synchronized fun stop() { if (active) end = SystemClock.elapsedRealtime(); active = false }
    private fun count(id: String) {
        if (counts.size < 256 || counts.containsKey(id)) counts[id] = (counts[id] ?: 0L) + 1L
    }
    @Synchronized fun pxc(cmd: Int, body: ByteArray) {
        if (!active) return
        packet("PXC_RX",cmd,body.size)
        val id = "PXC 0x" + cmd.toUInt().toString(16)
        count(id)
        if (details.size >= 128 && id !in details) return
        val row = JSONObject().put("bytes", body.size)
        if (body.size in 2..65536) runCatching {
            val obj = JSONObject(String(body, Charsets.UTF_8))
            row.put("capabilities",capabilities(obj))
            val names = JSONArray()
            for (name in obj.keys().asSequence().take(80)) {
                if (!name.matches(Regex("[A-Za-z_][A-Za-z_0-9]{0,39}"))) continue
                names.put(name)
                val v = obj.opt(name)
                if (name in listOf("music","tts","vr","talkie","autoChangeToBT","supportFunction","supportConnect","transportType","bluetoothPolicy","maxNaviIcon","usbSpeed","wifiSpeed","dpi","bluetooth","mode","width","height","displayRotation","status","supportH264IFrame","carConfig") && (v is Number || v is Boolean)) row.put(name,v)
                if (name in listOf("pxcVersion","protocolVersion","firmwareVersion") && v is String && v.matches(Regex("[0-9]{1,4}([.][0-9]{1,4}){1,4}"))) row.put(name,v)
            }
            row.put("fields", names)
        }
        details[id] = row
    }
    @Synchronized fun mirror(type: Int, body: ByteArray) {
        if (!active) return
        packet("MIRROR_RX",type,body.size)
        val id = "MIRROR 0x" + type.toString(16)
        count(id)
        val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        if (type == 32 && body.size >= 10) {
            val event = buf.getShort(0).toInt()
            count("input:$event")
            if (event == 4) {
                if (keys.size == 200) keys.removeFirst()
                keys.addLast("${SystemClock.elapsedRealtime()-start} ms: ${buf.getShort(8).toInt() and 65535}")
            }
            return
        }
        if (details.size >= 128 && id !in details) return
        val row = JSONObject().put("bytes",body.size)
        if (type == 16 && body.size >= 24) {
            row.put("width",buf.short.toInt() and 65535).put("height",buf.short.toInt() and 65535)
                .put("fps",buf.int).put("encoder",buf.int).put("codec",buf.int)
                .put("qualityMin",buf.short.toInt()).put("qualityMax",buf.short.toInt()).put("bitrate",buf.int)
            for (name in listOf("capScreenMode","touchMode","orientation","displayId","videoType","supportExtendProtocol"))
                if (buf.hasRemaining()) row.put(name,buf.get().toInt() and 255)
        }
        details[id] = row
    }
    @Synchronized fun snapshot() = JSONObject().put("recording",active)
        .put("durationMs",if (start == 0L) 0L else (if (active) SystemClock.elapsedRealtime() else end)-start)
        .put("packetColumns","count,payloadBytes,firstMs,lastMs,maxGapMs")
        .put("packets",JSONObject(stats.mapValues { JSONArray(it.value.toList()) }))
        .put("sampledTimeline",JSONArray(timeline)).put("phoneAudioSnapshots",routes.list)
        .put("androidApi",android.os.Build.VERSION.SDK_INT).put("counts",JSONObject(counts))
        .put("received",JSONObject(details)).put("keys",JSONArray(keys)).toString(2)
}

class HuDiagnostics : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title = "Диагностика ГУ"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,32,32,32) }
        val view = TextView(this).apply { text = HuTrace.snapshot(); setTextIsSelectable(true) }
        box.addView(TextView(this).apply {
            text = "Начните запись до подключения. Вернитесь назад и подключите ГУ. После проверки остановите запись и сохраните JSON. Данные хранятся до закрытия процесса. Новая запись удалит предыдущую."
        })
        fun button(label: String, action: () -> Unit) {
            box.addView(Button(this).apply { text = label; setOnClickListener { action(); view.text = HuTrace.snapshot() } })
        }
        button("Начать новую запись") { HuTrace.begin(); HuTrace.sample(this,"start") }
        button("Обновить") { HuTrace.sample(this,"refresh") }
        for (label in listOf("ГУ подключено","Кнопки руля","Музыка","Звук Wi-Fi","Голосовой ввод","Звонок","Штатный экран","Возврат в CarbitLink"))
            button("Метка: " + label) { HuTrace.sample(this,label) }
        button("Остановить запись") { HuTrace.sample(this,"stop"); HuTrace.stop() }
        button("Сохранить JSON") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE,"CarLink-HU.json")
            },42)
        }
        box.addView(view)
        setContentView(ScrollView(this).apply { addView(box) })
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode != 42 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val snapshot = HuTrace.snapshot()
        Thread {
            val ok = runCatching {
                requireNotNull(contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(snapshot) }
            }.isSuccess
            runOnUiThread { Toast.makeText(this, if (ok) "JSON сохранён" else "Ошибка сохранения JSON",Toast.LENGTH_LONG).show() }
        }.start()
    }
}