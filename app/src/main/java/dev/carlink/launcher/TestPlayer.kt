package dev.carlink.launcher

import android.media.*
import android.media.session.*
import android.os.*
import android.view.View
import android.widget.*
import kotlin.math.*

internal class TestPlayer(private val box: LinearLayout) {
    private val ctx = box.context
    private val label = TextView(ctx)
    private var job: Thread? = null
    private var session: MediaSession? = null
    private var route = 0
    private var song = 0
    private var frame = 0
    @Volatile private var gain = 0.18
    @Volatile private var repeat = true
    private var focus: AudioFocusRequest? = null
    private var resumeWifi = false
    private var focusAt = 0L
    private val manager = ctx.getSystemService(AudioManager::class.java)
    private fun releaseFocus(reason: String) {
        val request = focus ?: return
        focus = null
        val status = runCatching { manager.abandonAudioFocusRequest(request) }.getOrNull()
        HuTrace.note("FOCUS release reason=$reason status=$status")
    }
    private fun acquireFocus(): Boolean {
        var request: AudioFocusRequest? = null
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (focus != null && focus === request) {
                val now = SystemClock.elapsedRealtime()
                val event = when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "TRANSIENT"
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "DUCK"
                    AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
                    else -> change.toString()
                }
                HuTrace.note("FOCUS $event route=$route frame=$frame sinceLastMs=${now-focusAt} mode=${manager.mode}")
                focusAt = now
                when {
                    change == AudioManager.AUDIOFOCUS_GAIN && resumeWifi -> {
                        resumeWifi = false
                        if (route == 0 && LinkProbe.channel != null && label.isAttachedToWindow) {
                            HuTrace.note("TEST WiFi resume requested after focus gain frame=$frame")
                            play()
                        } else stop("resume_unavailable")
                    }
                    route == 0 && (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) -> {
                        if (job != null) {
                            resumeWifi = true
                            pause("focus_$event", keepFocus = true)
                        }
                    }
                    change < 0 -> pause("focus_$event")
                }
            }
        }
        val built = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper())).build()
        request = built
        val status = runCatching { manager.requestAudioFocus(built) }.onFailure {
            HuTrace.note("FOCUS error=${it.javaClass.simpleName}")
        }.getOrNull()
        HuTrace.note("FOCUS request route=$route status=$status")
        if (status != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focus = built
        focusAt = SystemClock.elapsedRealtime()
        return true
    }
    private val names = listOf("Wi-Fi PCM", "Bluetooth", "Динамик", "Система")
    private fun button(title: String, action: () -> Unit): Button =
        Button(ctx).apply { text = title; setOnClickListener { action() }; box.addView(this) }

    init {
        label.text = "Тестовый плеер · мелодия 1"
        label.setTextColor(android.graphics.Color.WHITE)
        box.addView(label)
        button("Выход: Wi-Fi PCM") {}
            .apply { setOnClickListener {
                stop("route_change")
                route = (route + 1) % names.size
                text = "Выход: " + names[route]
            } }
        button("Воспроизвести / пауза") { if (job == null) play() else pause() }
        button("Следующая мелодия") { next() }
        button("Стоп") { stop() }
        box.addView(CheckBox(ctx).apply {
            text = "Повтор"; isChecked = true
            setOnCheckedChangeListener { _, value -> repeat = value }
        })
        box.addView(SeekBar(ctx).apply {
            contentDescription = "Громкость тестовой мелодии"
            max = 100; progress = 18
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, user: Boolean) { gain = value / 100.0 }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        })
        label.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(v: View) { stop("view_detached") }
            override fun onViewAttachedToWindow(v: View) {}
        })
    }

    private fun state(value: Int) {
        session?.setPlaybackState(PlaybackState.Builder().setActions(566L or PlaybackState.ACTION_STOP)
            .setState(value, frame * 20L, if (value == 3) 1f else 0f).build())
    }
    private fun pause(reason: String = "ui_pause", keepFocus: Boolean = false) {
        job?.let { HuTrace.note("TEST request id=${it.id} reason=$reason frame=$frame") }
        if (!keepFocus) {
            resumeWifi = false
            releaseFocus(reason)
        }
        job?.interrupt(); job = null
        state(2); label.text = "Пауза"
    }
    private fun stop(reason: String = "ui_stop") {
        pause(reason); frame = 0
        session?.release(); session = null
        label.text = "Остановлено"
    }
    private fun next(reason: String = "ui_next") {
        stop(reason); song = 1 - song; play()
    }
    private fun play() {
        if (job != null) return
        if (resumeWifi) return
        if (focus == null && !acquireFocus()) {
            label.text = "Android не предоставил аудиофокус"
            return
        }
        val mode = route
        val tune = song
        val start = frame
        if (session == null) session = MediaSession(ctx, "CarLinkTest").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause("session_pause")
                override fun onStop() = stop("session_stop")
                override fun onSkipToNext() = next("session_next")
                override fun onSkipToPrevious() = next("session_previous")
            }, Handler(Looper.getMainLooper()))
            isActive = true
        }
        state(3)
        label.text = "Мелодия ${tune + 1} · запуск"
        job = Thread({
            val owner = Thread.currentThread()
            var result = "Завершено"
            var reason = "completed"
            try {
                synchronized(lock) {
                    if (!owner.isInterrupted) render(mode, tune, start, owner)
                    if (owner.isInterrupted) reason = "interrupted"
                }
            } catch (_: InterruptedException) {
                reason = "interrupted"
            } catch (e: Exception) { reason = "error:${e.javaClass.simpleName}:${if (e is IllegalStateException) e.message?.take(100) else e.stackTrace.firstOrNull()?.lineNumber}"; result = e.message ?: "Ошибка воспроизведения" }
            HuTrace.note("TEST termination id=${owner.id} reason=$reason")
            label.post { if (job === owner) { job = null; stop(); label.text = result } }
        }, "CarLinkTone").also { it.start() }
    }

    private fun render(mode: Int, tune: Int, start: Int, owner: Thread) {
        val p = if (mode == 0) checkNotNull(LinkProbe.channel) { "ГУ не подключено" } else null
        var track: AudioTrack? = null
        var opened = false
        var index = start
        var sent = 0
        var lost = 0
        val gaps = if (p != null) PcmGapMeter("test") else null
        HuTrace.note("TEST start id=${owner.id} mode=${names[mode]} tune=$tune frame=$start")
        val data = ByteArray(3840)
        val notes = if (tune == 0) intArrayOf(60,64,67,71,69,67,64,62,57,60,64,67,65,64,62,55)
                    else intArrayOf(65,69,72,76,74,72,69,67,64,67,71,74,72,69,67,64)
        try {
            if (p != null) {
                check(LinkProbe.audioBusy.compareAndSet(false,true)) { "Сначала остановите Wi-Fi Audio" }
                opened = true
                LinkProbe.denied = false
                check(p.sendP2C(0x20090, """{"type":4,"sampleRate":48000,"channel":2,"format":3,"maxDataSize":3840,"cacheTime":500}""".toByteArray())) { "Канал не готов" }
                Thread.sleep(300)
            } else {
                val audio = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).build()
                track = audio
                if (mode != 3) {
                    val type = if (mode == 1) AudioDeviceInfo.TYPE_BLUETOOTH_A2DP else AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    val device = ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { it.type == type } ?: error("Выход недоступен")
                    check(audio.setPreferredDevice(device)) { "Android отклонил выбор выхода" }
                }
                audio.play()
            }
            var deadline = System.nanoTime()
            while (!owner.isInterrupted) {
                for (i in 0 until 960) {
                    val sample = index * 960 + i
                    val beat = sample / 15000
                    val t = (sample % 15000) / 48000.0
                    val phase = 2 * PI * 440 * 2.0.pow((notes[beat % 16] - 69) / 12.0) * t
                    val v = ((sin(phase) + 0.25 * sin(phase * 2)) * min(1.0,t*100) *
                        min(1.0,(0.3125-t)*60) * exp(-4*t) * gain * 14000).toInt()
                    for (ch in 0..1) {
                        val x = if (beat % 2 == ch) v else v * 3 / 4
                        data[i*4+ch*2] = x.toByte()
                        data[i*4+ch*2+1] = (x shr 8).toByte()
                    }
                }
                if (p != null) {
                    check(LinkProbe.channel === p) { "Канал ГУ потерян или заменён" }
                    check(!LinkProbe.denied) { "ГУ отклонило звук" }
                    if (checkNotNull(gaps).record(p.sendP2C(0x60000030,data.copyOf()), data.size)) sent++ else lost++
                    deadline = maxOf(deadline + 20000000L, System.nanoTime())
                    java.util.concurrent.TimeUnit.NANOSECONDS.sleep(deadline - System.nanoTime())
                } else {
                    val audio = checkNotNull(track)
                    val written = audio.write(data,0,data.size)
                    check(written == data.size) { "AudioTrack write=$written expected=${data.size}" }
                }
                if (index % 250 == 0) HuTrace.note("TEST frame=$index queued=$sent rejected=$lost output=${track?.routedDevice?.type}")
                index++
                if (index % 10 == 1) {
                    val pos = index
                    val info = if (p != null) "PCM: в очереди $sent · отказов $lost" else
                        "Выход: " + (track?.routedDevice?.productName ?: "не определён")
                    label.post { if (job === owner) { frame = pos; label.text = "Мелодия ${tune+1} · $info" } }
                }
                if (index >= 1000) { if (!repeat) break; index = 0 }
            }
        } finally {
            gaps?.finish()
            HuTrace.note("TEST end id=${owner.id} frame=$index queued=$sent rejected=$lost output=${track?.routedDevice?.type} interrupted=${owner.isInterrupted}")
            track?.release()
            if (opened) {
                runCatching { p?.sendP2C(0x200d0, """{"type":4}""".toByteArray()) }
                LinkProbe.audioBusy.set(false)
            }
        }
    }
    companion object { private val lock = Any() }
}
