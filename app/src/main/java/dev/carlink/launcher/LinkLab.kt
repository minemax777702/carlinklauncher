package dev.carlink.launcher

import android.app.*
import android.content.Intent
import android.media.*
import android.media.projection.*
import android.os.*
import android.widget.*
import dev.caraalink.link.PxcChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object LinkProbe {
    val audioBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var wheelKey = 0
    @Volatile var night: Boolean? = null
    @Volatile var reverse: Boolean? = null
    @Volatile var mic: Boolean? = null
    @Volatile var calls: Boolean? = null
    private fun flag(obj: org.json.JSONObject, key: String): Boolean? =
        when (obj.opt(key)?.toString()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    @Volatile var lastPcm = 0L
    @Volatile var pcmSource: PxcChannel? = null
    @Volatile var pcmStatus = "Wi-Fi Audio выключен"
    @Volatile var channel: PxcChannel? = null
    @Volatile var denied=false
    @Volatile var ack: CountDownLatch? = null
    @Volatile var logging = false
    private val events = java.util.ArrayDeque<String>()
    private var dimensions = ""
    @Synchronized fun attach(source: PxcChannel, w: Int, h: Int) {
        channel = source
        dimensions = """{"displayRotation":1,"width":$w,"height":$h,"enableAccessibility":false,"enableAOAHid":false}"""
        record("Видео $w × $h")
    }
    @Synchronized fun detach(source: PxcChannel) {
        if (channel === source) { channel = null; night = null; reverse = null; mic = null; calls = null; wheelKey = 0 }
    }
    @Synchronized fun display() {
        val sent = channel?.sendP2C(0x20020, dimensions.toByteArray()) == true
        record("0x20020: $sent $dimensions")
    }
    @Synchronized fun record(line: String) {
        if (!line.startsWith("RX ")) HuTrace.note(line)
        if (events.size >= 100) events.removeFirst()
        events.addLast("${SystemClock.elapsedRealtime()} $line")
    }
    @Synchronized fun report() = events.joinToString("\n")
    fun receive(source: PxcChannel, cmd: Int, body: ByteArray) {
        if ((cmd == 0x10010 || cmd == 0x10200 || cmd == 0x10460) && body.size in 2..131072) runCatching {
            val obj = org.json.JSONObject(String(body, Charsets.UTF_8))
            if (cmd == 0x10010) {
                val config = obj.optJSONObject("carConfig") ?: runCatching { org.json.JSONObject(obj.optString("carConfig")) }.getOrNull() ?: obj
                mic = flag(config,"supportMic") ?: flag(obj,"supportMic")
                calls = flag(config,"supportBTCall") ?: flag(obj,"supportBTCall")
            }
            if (cmd == 0x10010) HuTrace.note("HU mic=$mic calls=$calls")
            flag(obj,"night")?.let { if (night != it) HuTrace.note("HU night=$it"); night = it }
            flag(obj,"reversing")?.let { if (reverse != it) HuTrace.note("HU reversing=$it"); reverse = it }
        }
        if (source === channel && cmd == 0x20091) {
            val reply = runCatching { org.json.JSONObject(String(body)) }.getOrNull()
            denied = reply?.optBoolean("success",true)==false || reply?.optBoolean("enabled",true)==false || (reply?.optInt("error",0) ?: 0)!=0
            HuTrace.note("ACK 0x20091 · явный отказ: $denied")
            ack?.countDown()
        }
        if (!logging || cmd == 0x70000000 || cmd == 0x70000001) return
        val keys = if (body.size in 2..8192 && body[0].toInt() == 123) runCatching {
            org.json.JSONObject(String(body, Charsets.UTF_8)).keys().asSequence().filter {
                it.matches(Regex("[a-zA-Z_]{1,32}"))
            }.take(24).joinToString()
        }.getOrDefault("") else ""
        record("RX 0x${cmd.toString(16)} ${body.size} B $keys")
    }
}

open class LinkLab : Activity() {
    private fun openBluetoothProfiles() {
        Toast.makeText(this, "Выберите автомобиль и отключите только «Мультимедиа». Проверьте кнопки руля: они могут отключиться вместе со звуком.", Toast.LENGTH_LONG).show()
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        }.onFailure {
            Toast.makeText(this, "Откройте настройки Bluetooth вручную", Toast.LENGTH_SHORT).show()
        }
    }

    protected fun launchAudio() {
        if (getSharedPreferences("wireless", MODE_PRIVATE).getInt("audioRoute", 0) == 1) {
            Toast.makeText(this, "Wi-Fi Audio отключён: Настройки → Звук → Bluetooth", Toast.LENGTH_LONG).show()
            return
        }
        HuTrace.note("Запрос Wi-Fi Audio")
        if (LinkProbe.channel == null) { HuTrace.note("Нет PXC"); Toast.makeText(this,"Подключите ГУ по Wi-Fi",1).show() }
        else if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=0) requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),1)
        else startActivityForResult(manager.createScreenCaptureIntent(),2)
    }
    private val manager get() = getSystemService(MediaProjectionManager::class.java)
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (this is HuDiagnostics) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val log = TextView(this).apply { setTextIsSelectable(true); text = LinkProbe.report() }
        fun button(label: String, run: () -> Unit) {
            box.addView(Button(this).apply { text = label; setOnClickListener { run(); log.text = LinkProbe.report() } })
        }
        box.addView(CheckBox(this).apply {
            text = "Журнал PXC · до 100 событий в памяти"
            isChecked = LinkProbe.logging
            setOnCheckedChangeListener { _, value -> LinkProbe.logging = value }
        })
        button("Запустить Wi-Fi Audio · разрешить захват") { launchAudio() }
        button("Bluetooth · настройка профилей автомобиля") { openBluetoothProfiles() }
        button("Остановить звук") { stopService(Intent(this, WifiAudio::class.java)) }
        button("Передать текущий размер ГУ · 0x20020") { LinkProbe.display() }
        button("Обновить журнал") {}
        box.addView(log)
        setContentView(ScrollView(this).apply { addView(box) })
        if (state == null && intent.getBooleanExtra("requestWifiAudio", false)) launchAudio()
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code==1 && results.firstOrNull()!=0) HuTrace.note("Нет разрешения RECORD_AUDIO")
        if (code == 1 && results.firstOrNull() == 0) startActivityForResult(manager.createScreenCaptureIntent(), 2)
    }
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code==2 && result!=RESULT_OK) HuTrace.note("Захват отменён")
        if (code == 2 && result == RESULT_OK && data != null)
            runCatching { startForegroundService(Intent(this, WifiAudio::class.java).putExtra("grant", data).putExtra("force",this is HuDiagnostics)) }.onFailure { HuTrace.note("Ошибка запуска: "+it.javaClass.simpleName) }
    }
}

class WifiAudio : Service() {
    private val soundPrefs by lazy { getSharedPreferences("wireless", MODE_PRIVATE) }
    private val priority get() = getSharedPreferences("wireless", MODE_PRIVATE)
        .getBoolean("wifiAudioPriority", false)
    @Volatile private var bluetoothChanged = 0L
    private val devices = object : AudioDeviceCallback() {
        private fun changed(list: Array<out AudioDeviceInfo>, added: Boolean) {
            if (priority && list.any { it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }) {
                bluetoothChanged = SystemClock.elapsedRealtime()
                LinkProbe.record("A2DP: доступность выхода=$added")
            }
        }
        override fun onAudioDevicesAdded(list: Array<out AudioDeviceInfo>) = changed(list, true)
        override fun onAudioDevicesRemoved(list: Array<out AudioDeviceInfo>) = changed(list, false)
    }
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            if (priority) LinkProbe.record("Активных MEDIA: " + configs.count {
                it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
            })
        }
    }

    private fun recoveringSender(p: PxcChannel, size: Int): (ByteArray) -> Boolean {
        var failures = 0
        var attempts = 0
        var retryAt = 0L
        return { data ->
            val now = SystemClock.elapsedRealtime()
            val threshold = if (failures >= 3 && bluetoothChanged > 0L &&
                now - bluetoothChanged < soundPrefs.getInt("pcmWindow", 5).coerceIn(2, 15) * 1000L && priority &&
                getSystemService(AudioManager::class.java).mode == AudioManager.MODE_NORMAL) 3 else 10
            if (failures >= threshold && now >= retryAt && attempts < getSharedPreferences("wireless", MODE_PRIVATE).getInt("pcmRetries", 3).coerceIn(0, 5) &&
                LinkProbe.channel === p && !LinkProbe.denied) {
                attempts++
                retryAt = now + (soundPrefs.getInt("pcmDelay", 1000).coerceIn(250, 2000).toLong() shl (attempts - 1))
                val started = p.sendP2C(0x20090, musicConfig(size))
                HuTrace.note("PCM retry=$attempts queued=$started")
            }
            val sent = !LinkProbe.denied && LinkProbe.channel === p &&
                p.sendP2C(0x60000030, data)
            if (sent) {
                LinkProbe.pcmSource = p
                LinkProbe.lastPcm = SystemClock.elapsedRealtime()
            }
            if (sent) {
                if (failures >= 10) HuTrace.note("PCM: отправка возобновлена")
                failures = 0
                if (now >= retryAt) attempts = 0
            } else failures++
            sent
        }
    }

    private fun bufferedReader(
        queue: java.util.concurrent.ArrayBlockingQueue<ByteArray>,
        dropped: java.util.concurrent.atomic.AtomicInteger
    ): () -> ByteArray {
        val base = soundPrefs.getInt("pcmPrime", 60).coerceIn(40, 100) / 20
        var target = base
        var deadline = 0L
        var stableSince = System.nanoTime()
        var lastDrops = 0
        HuTrace.note("PCM buffer start targetMs=${base * 20} capacityMs=240")
        return {
            val wait = deadline - System.nanoTime()
            if (deadline != 0L && wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
            val now = System.nanoTime()
            val empty = queue.isEmpty()
            val losses = dropped.get()
            if (deadline != 0L && (empty || losses != lastDrops)) {
                target = if (empty) minOf(8, target + 1) else maxOf(base, target - 1)
                stableSince = now
                HuTrace.note("PCM buffer empty=$empty dropped=$losses targetMs=${target * 20}")
            } else if (target > base && now - stableSince >= 10_000_000_000L) {
                target--
                stableSince = now
                HuTrace.note("PCM buffer stable targetMs=${target * 20}")
            }
            lastDrops = losses
            if (deadline == 0L || empty) {
                while (queue.size < target) Thread.sleep(2)
                if (deadline != 0L) HuTrace.note("PCM refillMs=${(System.nanoTime()-now)/1_000_000L}")
                deadline = System.nanoTime()
            }
            val depth = queue.size
            val packet = queue.take()
            val duration = packet.size * 1_000_000_000L / 192_000L
            val correction = (depth - target).coerceIn(-1, 2)
            deadline = maxOf(deadline, System.nanoTime() - 2_000_000L) +
                duration * (100 - correction) / 100
            packet
        }
    }

    private fun streamPcm(audio: AudioRecord, p: PxcChannel, packetBytes: Int, limit: Long) {
        val queue = java.util.concurrent.ArrayBlockingQueue<ByteArray>(12)
        val owner = Thread.currentThread()
        val dropped = java.util.concurrent.atomic.AtomicInteger()
        fun active() = !owner.isInterrupted && !LinkProbe.denied &&
            LinkProbe.channel === p && SystemClock.elapsedRealtime() < limit

        val sendPacket = recoveringSender(p, packetBytes)
        val nextPacket = bufferedReader(queue, dropped)
        val gaps = PcmGapMeter("capture")
        val sender = Thread({
            var sent = 0
            var skipped = 0
            var silent = 0
            var tested = false
            try {
                while (active() && !Thread.currentThread().isInterrupted) {
                    val data = nextPacket()
                    if (!active() || Thread.currentThread().isInterrupted) break
                    val audible = data.any { it.toInt() != 0 }
                    silent = if (audible) 0 else silent + 1
                    if (gaps.record(sendPacket(data), data.size)) sent++ else skipped++
                    if (!tested && sent >= 5 && audible) {
                        tested = true
                        if (soundPrefs.getBoolean("pcmMute", true)) quietPhone()
                    }
                    if (tested && silent == 75) restorePhone()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                HuTrace.note("PCM TX: ${e.javaClass.simpleName}")
            } finally {
                gaps.finish()
                HuTrace.note("PCM end sent=$sent skipped=$skipped dropped=${dropped.get()}")
            }
        }, "CarLinkPCM-TX")
        sender.start()
        try {
            val buf = ByteArray(packetBytes)
            while (active() && sender.isAlive) {
                val n = audio.read(buf, 0, buf.size)
                if (n <= 0) {
                    LinkProbe.record("AudioRecord: $n")
                    break
                }
                val data = buf.copyOf(n)
                if (!queue.offer(data)) {
                    if (queue.poll() != null) dropped.incrementAndGet()
                    queue.offer(data)
                }
            }
        } finally {
            sender.interrupt()
            var interrupted = Thread.interrupted()
            while (sender.isAlive) {
                try { sender.join() } catch (_: InterruptedException) { interrupted = true }
            }
            if (interrupted) owner.interrupt()
        }
    }

    private fun musicConfig(packetBytes: Int): ByteArray =
        """{"type":4,"sampleRate":48000,"channel":2,"format":3,"maxDataSize":$packetBytes,"cacheTime":${soundPrefs.getInt("pcmCache", 500).coerceIn(100, 1000)}}""".toByteArray()

    private var mutedByCapture = false
    private var closing = false
    @Synchronized private fun quietPhone() {
        if (closing || mutedByCapture) return
        runCatching {
            val manager = getSystemService(AudioManager::class.java)
            val stream = AudioManager.STREAM_MUSIC
            if (manager.isStreamMute(stream) || manager.getStreamVolume(stream) <= 0 ||
                manager.isVolumeFixed || manager.mode != AudioManager.MODE_NORMAL) return
            if (!soundPrefs.edit().putBoolean("pcmMuteRecoveryPending", true).commit()) return
            mutedByCapture = true
            manager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
            mutedByCapture = manager.isStreamMute(stream)
            if (!mutedByCapture) soundPrefs.edit().remove("pcmMuteRecoveryPending").commit()
            LinkProbe.record("MEDIA ADJUST_MUTE: $mutedByCapture")
        }.onFailure { LinkProbe.record("Не удалось приглушить MEDIA: ${it.javaClass.simpleName}") }
    }
    @Synchronized private fun restorePhone() {
        if (!mutedByCapture) return
        runCatching {
            val manager = getSystemService(AudioManager::class.java)
            val stream = AudioManager.STREAM_MUSIC
            if (manager.isStreamMute(stream))
                manager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            mutedByCapture = manager.isStreamMute(stream)
            if (!mutedByCapture) soundPrefs.edit().remove("pcmMuteRecoveryPending").commit()
            LinkProbe.record("MEDIA ADJUST_UNMUTE: ${!mutedByCapture}")
        }.onFailure { LinkProbe.record("Ошибка восстановления MEDIA: ${it.javaClass.simpleName}") }
    }
    private var worker: Thread? = null
    private var projection: MediaProjection? = null
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (worker != null) return START_NOT_STICKY
        val route = soundPrefs.getInt("audioRoute", 0)
        if (route == 1) { stopSelf(); return START_NOT_STICKY }
        val force = route == 2 || intent?.getBooleanExtra("force",false)==true
        val grant = intent?.getParcelableExtra<Intent>("grant")
        val p = LinkProbe.channel
        if (grant == null || p == null) { stopSelf(); return START_NOT_STICKY }
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("wifi_pcm", "Звук автомобиля", NotificationManager.IMPORTANCE_LOW))
            startForeground(10932, Notification.Builder(this, "wifi_pcm")
                .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("CarbitLink · передача звука")
                .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, LinkLab::class.java), PendingIntent.FLAG_IMMUTABLE))
                .build(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val mp = requireNotNull(getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, grant))
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, Handler(Looper.getMainLooper()))
            val am = getSystemService(AudioManager::class.java)
            runCatching { am.registerAudioDeviceCallback(devices, Handler(mainLooper)) }
            runCatching { am.registerAudioPlaybackCallback(playback, Handler(mainLooper)) }
            worker = Thread({
                if (!LinkProbe.audioBusy.compareAndSet(false,true)) { stopSelf(); return@Thread }
                fun transmit(p: PxcChannel) {
                    val latch = CountDownLatch(1)
                    var recorder: AudioRecord? = null
                    try {
                        LinkProbe.pcmStatus = "Wi-Fi: согласование"
                        LinkProbe.denied=false
                        LinkProbe.ack = latch
                        val packetBytes = 3840
                        if (!p.sendP2C(0x20090, musicConfig(packetBytes))) return
                        if (!latch.await(2, TimeUnit.SECONDS)) {
                            LinkProbe.record("Нет ответа 0x20091 за 2 с")
                            if (!force || LinkProbe.channel !== p) return
                            LinkProbe.record("Пробная передача без ACK · 30 минут")
                        }
                        if (LinkProbe.denied) return
                        val limit = if (latch.count>0) SystemClock.elapsedRealtime() + 30L * 60_000L else Long.MAX_VALUE
                        val capture = AudioPlaybackCaptureConfiguration.Builder(mp)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
                        val audio = AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture)
                            .setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build())
                            .setBufferSizeInBytes(maxOf(15360, AudioRecord.getMinBufferSize(48000, 12, 2))).build()
                        recorder = audio
                        audio.startRecording()
                        LinkProbe.record("Захват MEDIA запущен")
                        HuTrace.note("PCM rate=${audio.sampleRate} channels=${audio.channelCount} encoding=${audio.audioFormat} force=$force")
                        LinkProbe.pcmStatus = "Wi-Fi: нет отправки PCM"
                        streamPcm(audio, p, packetBytes, limit)
                    } catch (e: Exception) {
                        LinkProbe.record("Аудио: ${e.javaClass.simpleName}")
                    } finally {
                        if (LinkProbe.ack === latch) LinkProbe.ack = null
                        LinkProbe.record("Завершение PCM")
                        restorePhone()
                        runCatching { recorder?.release() }
                        runCatching { p.sendP2C(0x200d0, """{"type":4}""".toByteArray()) }
                    }
                }
                try {
                    var current = requireNotNull(p)
                    while (!Thread.currentThread().isInterrupted && !closing) {
                        try {
                            transmit(current)
                        } catch (e: Exception) {
                            if (e is InterruptedException || LinkProbe.channel === current) throw e
                        }
                        if (LinkProbe.channel === current || closing ||
                            soundPrefs.getInt("audioRoute", 0) != 2) break
                        LinkProbe.pcmStatus = "Wi-Fi: ожидание ГУ"
                        HuTrace.note("PCM: ожидание нового канала ГУ до 120 с")
                        val deadline = SystemClock.elapsedRealtime() + 120_000L
                        while (!closing && SystemClock.elapsedRealtime() < deadline &&
                            soundPrefs.getInt("audioRoute", 0) == 2) {
                            val next = LinkProbe.channel
                            if (next != null && next !== current) {
                                current = next
                                HuTrace.note("PCM: повторное согласование с ГУ")
                                break
                            }
                            Thread.sleep(250)
                        }
                        if (LinkProbe.channel !== current || soundPrefs.getInt("audioRoute", 0) != 2) break
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (e: Exception) {
                    LinkProbe.record("PCM: ${e.javaClass.simpleName}")
                } finally {
                    LinkProbe.audioBusy.set(false)
                    LinkProbe.pcmSource = null
                    LinkProbe.pcmStatus = "Wi-Fi Audio выключен"
                    stopSelf()
                }
            }, "CarLinkPCM").apply { start() }
        } catch (e: Exception) {
            LinkProbe.record("Захват: ${e.javaClass.simpleName}")
            stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        synchronized(this) { closing=true; restorePhone() }
        val am = getSystemService(AudioManager::class.java)
        runCatching { am.unregisterAudioDeviceCallback(devices) }
        runCatching { am.unregisterAudioPlaybackCallback(playback) }
        worker?.interrupt()
        projection?.stop()
        super.onDestroy()
    }
}

internal class PcmGapMeter(private val source: String) {
    private var expected = 0L
    private var rejects = 0
    private var count = 0
    private var total = 0L
    private var peak = 0L

    fun record(accepted: Boolean, bytes: Int): Boolean {
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        if (!accepted) {
            if (expected == 0L) expected = now
            rejects++
            return false
        }
        measure(now, false)
        expected = now + bytes * 1_000_000_000L / 192_000L
        rejects = 0
        return true
    }

    private fun measure(now: Long, open: Boolean) {
        if (expected == 0L) return
        val gap = (now - expected).coerceAtLeast(0L)
        if (gap < 10_000_000L) return
        count++
        total += gap
        peak = maxOf(peak, gap)
        HuTrace.note("PCM gap source=$source durationMs=${gap / 1_000_000L} rejected=$rejects open=$open")
    }

    fun finish() {
        measure(android.os.SystemClock.elapsedRealtimeNanos(), true)
        HuTrace.note("PCM gaps source=$source count=$count totalMs=${total / 1_000_000L} maxMs=${peak / 1_000_000L}")
    }
}
