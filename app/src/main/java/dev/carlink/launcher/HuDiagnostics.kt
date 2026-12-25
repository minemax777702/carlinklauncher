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
    private val changes=java.util.ArrayDeque<JSONObject>()
    @JvmStatic @Synchronized fun note(s:String) {
        if (!active) return
        if (timeline.size>=4096) { timeline.removeFirst(); lost++ }
        timeline.addLast("${SystemClock.elapsedRealtime()-start} $s")
    }
    private var start = 0L
    private var worker: java.util.concurrent.ScheduledExecutorService? = null
    private var file: java.io.File? = null
    private var frames = LongArray(6)
    private var last = 0L
    private var cpu = 0L
    private val samples = java.util.ArrayDeque<JSONObject>()
    private val pending = mutableMapOf<String,Long>()
    private var lost = 0L
    fun video(encoded:Boolean, bytes:Int, age:Long) {
        if (!active) return
        synchronized(this) {
            if (!active) return
            if (encoded) frames[0]++ else {
                frames[1]++
                frames[2] += bytes.toLong()
                frames[3] = maxOf(frames[3],age)
            }
        }
    }
    private fun tick(c:android.content.Context) {
        if (!active) return
        val row = JSONObject()
        val runtime = Runtime.getRuntime()
        row.put("heapBytes",runtime.totalMemory()-runtime.freeMemory())
        row.put("nativeHeapBytes",android.os.Debug.getNativeHeapAllocatedSize())
        runCatching { row.put("thermal",c.getSystemService(android.os.PowerManager::class.java).currentThermalStatus) }
        runCatching {
            val a = c.getSystemService(android.media.AudioManager::class.java)
            row.put("mode",a.mode).put("music",a.isMusicActive)
            row.put("inputs",JSONArray(a.getDevices(1).map { it.type }))
            row.put("outputs",JSONArray(a.getDevices(2).map { it.type }))
            if (android.os.Build.VERSION.SDK_INT >= 31) row.put("communicationDevice",a.communicationDevice?.type ?: 0)
            row.put("sco",a.isBluetoothScoOn)
        }
        runCatching {
            val links = JSONArray()
            for (n in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()))
                if (n.isUp && n.name.startsWith("p2p")) links.put(n.mtu)
            row.put("p2pMtu",links)
        }
        synchronized(this) {
            if (!active || worker?.isShutdown != false) return
            val now = SystemClock.elapsedRealtime()
            val dt = maxOf(1L,now-last)
            val t = android.os.Process.getElapsedCpuTime()
            row.put("ms",now-start).put("windowMs",dt).put("cpuOneCorePct",100.0*(t-cpu)/dt)
                .put("encoded",frames[0]).put("submitted",frames[1]).put("videoBytes",frames[2])
                .put("maxBacklogMs",frames[3]).put("touchPackets",frames[4]).put("videoRequests",frames[5])
            last=now; cpu=t; frames.fill(0)
            if (samples.size >= 900) samples.removeFirst()
            samples.addLast(row)
        }
    }
    private fun checkpoint(target:java.io.File) {
        runCatching {
            val tmp = java.io.File(target.parentFile,target.name+".tmp")
            tmp.writeText(snapshot())
            tmp.renameTo(target)
        }
    }
    @Synchronized fun export(c:android.content.Context):String {
        val f = java.io.File(c.noBackupFilesDir,"hu-last.json")
        return if (start==0L && f.isFile) f.readText() else snapshot()
    }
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
            if (channel=="VIDEO_RX") frames[5]++
            if (channel=="MIRROR_RX" && code==32) frames[4]++
            if (channel.endsWith("_Close")) file?.let { f ->
                worker?.let { e ->
                    e.execute { if(worker===e) checkpoint(f) }
                    e.schedule({ if(worker===e) checkpoint(f) },2,java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            if (channel!="VIDEO_RX" && code !in listOf(0x70000000,0x70000001,0x60000030) && !(channel.startsWith("MIRROR") && code in  listOf(32,64,65))) {
                if (timeline.size >= 4096) { timeline.removeFirst(); lost++ }
                timeline.addLast("$now $id $size")
            }
        }
    }
    private fun capabilities(obj:JSONObject, depth:Int=0):JSONObject {
        val out = JSONObject()
        if (depth > 2) return out
        for (k in obj.keys().asSequence().take(64)) {
            if (!k.matches(Regex("(?i)(mirrorMode|useBTCallRecords|carMicSupportFeature|support|enable|audio|video|screen|display|touch|bluetooth|wifi|gps|voice|mic|hud|key|call|navi|carConfig|mode|width|height|fps|codec|status|music|tts|vr|talkie)[a-zA-Z_0-9]{0,32}"))) continue
            if (k.contains(Regex("(?i)(uuid|serial|password|token|address|number|secret|mac|phoneId)"))) continue
            val v = obj.opt(k)
            when (v) {
                is Boolean, is Number -> {
                    out.put(k,v)
                    if (k=="supportFunction" && v is Number) out.put("setBits",JSONArray((0..31).filter { v.toInt() and (1 shl it) != 0 }))
                }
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
    @Synchronized fun begin(c:android.content.Context) {
        worker?.shutdownNow(); samples.clear(); pending.clear(); lost=0; frames.fill(0)
        end = 0L
        stats.clear()
        timeline.clear(); changes.clear()
        routes.list = JSONArray()
        counts.clear()
        details.clear()
        keys.clear()
        start = SystemClock.elapsedRealtime()
        active = true
        val prefs = c.getSharedPreferences("wireless",0)
        for (key in listOf("huDisplay","huMic","huCalls","huReverse","huNight","huWheel","pxcExperiment","pxcMusic","pxcNoBt","pcmMute","wifiAudioPriority")) {
            note("CONFIG $key=" + prefs.getBoolean(key,key=="huWheel" || key=="pcmMute"))
        }
        note("CONFIG audioRoute=" + prefs.getInt("audioRoute",0))
        note("HU initial night=${LinkProbe.night} reversing=${LinkProbe.reverse} mic=${LinkProbe.mic} calls=${LinkProbe.calls}")
        last=start; cpu=android.os.Process.getElapsedCpuTime()
        val app = c.applicationContext
        val target = java.io.File(app.noBackupFilesDir,"hu-last.json")
        file=target
        val exec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        worker=exec
        exec.scheduleWithFixedDelay({runCatching { tick(app) }},0,2,java.util.concurrent.TimeUnit.SECONDS)
        exec.scheduleWithFixedDelay({if (worker===exec) checkpoint(target)},3,10,java.util.concurrent.TimeUnit.SECONDS)
    }
    @Synchronized fun stop() { if (active) end = SystemClock.elapsedRealtime(); active = false
        worker?.let { e -> file?.let { f -> e.execute { checkpoint(f) } }; e.shutdown() }
        worker=null
    }
    private fun count(id: String) {
        if (counts.size < 256 || counts.containsKey(id)) counts[id] = (counts[id] ?: 0L) + 1L
    }
    @Synchronized fun pxc(cmd: Int, body: ByteArray, tx:Boolean=false) {
        if (!active) return
        packet(if(tx) "PXC_TX" else "PXC_RX",cmd,body.size)
        if(cmd==0x70000000 || cmd==0x70000001 || cmd==0x60000030 || cmd==0x103A0) return
        val id = (if(tx) "TX PXC 0x" else "PXC 0x") + cmd.toUInt().toString(16)
        count(id)
        if (details.size >= 128 && id !in details) return
        val row = JSONObject().put("bytes", body.size)
        val now=SystemClock.elapsedRealtime()
        if (cmd and 1 == 0 && pending.size < 256) pending["$tx:$cmd"]=now
        else pending.remove("${!tx}:${cmd-1}")?.let { row.put("estimatedPairMs",now-it) }
        if (body.size in 2..65536) runCatching {
            val obj = JSONObject(String(body, Charsets.UTF_8))
            row.put("capabilities",capabilities(obj))
            if (cmd in listOf(0x20090,0x20091,0x200d0,0x200d1,0x10020))
                for (field in listOf("type","sampleRate","channel","format","result","code","error","success","enabled"))
                    obj.opt(field)?.let { if (it is Boolean || it is Number) row.put(field,it) }
            if(cmd==0x10470) {
                val arr=obj.optJSONArray("cmds")
                row.put("cnt",obj.optInt("cnt",-1)).put("type",obj.optInt("type",-1)).put("length",arr?.length() ?: -1)
                val items=JSONArray()
                if(arr!=null) for(i in 0 until minOf(512,arr.length())) {
                    val item=arr.optJSONObject(i) ?: continue
                    val safe=JSONObject().put("index",i)
                    for(k in listOf("FunId","PauseMusic","thresholdLevel","RegCmd","responser")) {
                        val v=item.opt(k)
                        when {
                            v is Number || v is Boolean -> safe.put(k,v)
                            v is String && v.matches(Regex("[0-9]{1,6}|true|false")) -> safe.put(k,v)
                            v is String -> {
                                safe.put(k+"Length",v.length)
                                safe.put(k+"Categories",JSONArray(listOf("音乐","下一首","上一首","暂停","播放","导航","电话","音量","next","previous","music","pause","play","volume","трек","музык","навигац","звон").filter { v.contains(it,true) }))
                            }
                            v is JSONArray -> safe.put(k+"Count",v.length())
                        }
                    }
                    for(k in listOf("id","cmd","type","cmdId","action","code")) if(item.opt(k) is Number) safe.put(k,item.opt(k))
                    if(i==0) row.put("schema",JSONArray(item.keys().asSequence().filter { it.matches(Regex("[A-Za-z_]{1,32}")) }.take(32).toList()))
                    if(safe.length()>0) items.put(safe)
                }
                row.put("commands",items)
            }
            val names = JSONArray()
            for (name in obj.keys().asSequence().take(80)) {
                if (!name.matches(Regex("[A-Za-z_][A-Za-z_0-9]{0,39}"))) continue
                names.put(name)
                val v = obj.opt(name)
                if (name in listOf("night","reversing","supportMic","supportBTCall","type","code","result","state","value","enabled","mirrorMode","carMicSupportFeature","music","tts","vr","talkie","autoChangeToBT","supportFunction","supportConnect","transportType","bluetoothPolicy","maxNaviIcon","usbSpeed","wifiSpeed","dpi","bluetooth","mode","width","height","displayRotation","status","supportH264IFrame","carConfig") && (v is Number || v is Boolean)) row.put(name,v)
                if (name in listOf("pxcVersion","protocolVersion","firmwareVersion") && v is String && v.matches(Regex("[0-9]{1,4}([.][0-9]{1,4}){1,4}"))) row.put(name,v)
            }
            val cfg=obj.optJSONObject("carConfig") ?: runCatching { JSONObject(obj.optString("carConfig")) }.getOrNull()
            if(cfg!=null) row.put("configFlags",capabilities(cfg))
            if(obj.optString("night") in listOf("true","false","0","1") && obj.opt("night") is String) row.put("night",obj.optString("night"))
            row.put("fields", names)
        }
        if(cmd in listOf(0x10460,0x10200,0x10690,0x10610,0x103F0,0x20090,0x20091,0x200d0,0x200d1,0x10020)) {
            if(changes.size>=256) changes.removeFirst()
            changes.addLast(JSONObject().put("ms",now-start).put("command",id).put("data",row))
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
    @Synchronized fun snapshot() = JSONObject().put("recording",active).put("changes",JSONArray(changes))
        .put("samples",JSONArray(samples)).put("timelineEvictions",lost)
        .put("durationMs",if (start == 0L) 0L else (if (active) SystemClock.elapsedRealtime() else end)-start)
        .put("packetColumns","count,payloadBytes,firstMs,lastMs,maxGapMs")
        .put("packets",JSONObject(stats.mapValues { JSONArray(it.value.toList()) }))
        .put("sampledTimeline",JSONArray(timeline)).put("phoneAudioSnapshots",routes.list)
        .put("androidApi",android.os.Build.VERSION.SDK_INT).put("counts",JSONObject(counts))
        .put("received",JSONObject(details)).put("keys",JSONArray(keys)).toString(2)
}

class HuDiagnostics : LinkLab() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        HuTrace.note("Diagnostics create")
        title = "Диагностика ГУ"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,32,32,32) }
        val view = TextView(this).apply { text = LinkProbe.report().takeLast(800) + "\n" + HuTrace.snapshot().take(600); setTextIsSelectable(true) }
        box.addView(TextView(this).apply {
            text = "Начните запись до подключения. Вернитесь назад и подключите ГУ. После проверки остановите запись и сохраните ZIP. Автосохранение каждые 10 секунд. Новая запись удалит предыдущую."
        })
        fun button(label: String, action: () -> Unit) {
            box.addView(Button(this).apply { text = label; setOnClickListener { action(); view.text = HuTrace.snapshot() } })
        }
        button("Начать новую запись") { HuTrace.begin(this); HuTrace.sample(this,"start") }
        button("Обновить") { HuTrace.sample(this,"refresh") }
        button("Принудительный тест Wi-Fi Audio · без ответа до 30 мин") { launchAudio() }
        button("Остановить звук") { stopService(Intent(this,WifiAudio::class.java)) }
        button("Остановить запись") { stopService(Intent(this,WifiAudio::class.java)); HuTrace.sample(this,"stop"); HuTrace.stop() }
        button("Экспорт ZIP · текущая или последняя запись") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE,"CarLink-HU.zip")
            },42)
        }
        box.addView(view)
        setContentView(ScrollView(this).apply { addView(box) })
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode != 42 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        
        Thread {
            val ok = runCatching {
                val root=JSONObject(HuTrace.export(applicationContext))
                java.util.zip.ZipOutputStream(requireNotNull(contentResolver.openOutputStream(uri,"wt"))).use { zip ->
                    for (key in listOf("changes","samples","received","packets","sampledTimeline","phoneAudioSnapshots","keys","summary")) {
                        val value=if(key=="summary") root else root.remove(key)
                        zip.putNextEntry(java.util.zip.ZipEntry("$key.json"))
                        zip.write(value.toString().toByteArray())
                        zip.closeEntry()
                    }
                }
            }.isSuccess
            runOnUiThread { Toast.makeText(this, if (ok) "ZIP сохранён" else "Ошибка сохранения JSON",Toast.LENGTH_LONG).show() }
        }.start()
    }
}