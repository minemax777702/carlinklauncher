package dev.caraalink.link

import java.util.ArrayDeque

/** Bounded video buffering. Never remove individual ADB chunks from an in-flight message. */
internal class FrameRelay(private val requestKey: () -> Unit, private val firstFrame: () -> Unit) {
    private var stream: MirrorStream? = null
    private var config: ByteArray? = null
    private var sentConfig = false
    private var waitingForKey = true
    private var pull = true
    private var enabled = false
    private var reported = false
    private var lastKeyRequest = 0L
    private val frames = ArrayDeque<ByteArray>()
    private val requests = ArrayDeque<Long>()
    private var congested = false
    private var sequence = 0L

    private var minimumGapNs = 0L

    @Synchronized fun configure(pullMode: Boolean, fps: Int = 30) {
        minimumGapNs = 1_000_000_000L / fps.coerceIn(1, 60)
        pull = pullMode
        config = null
        stream?.let { target -> repeat(requests.size) { target.write(MirrorDataChannel.NO_FRAME) } }
        reset()
    }

    @Synchronized fun start() {
        enabled = true
        askKey()
    }

    @Synchronized fun open(value: MirrorStream) {
        stream = value
        reset()
        askKey()
    }

    @Synchronized fun close(value: MirrorStream) {
        if (stream === value) {
            stream = null
            reset()
        }
    }

    @Synchronized fun reset() {
        frames.clear()
        requests.clear()
        waitingForKey = true
        sentConfig = false
        reported = false
        lastKeyRequest = 0
        congested = false
    }

    @Synchronized fun release() {
        stream = null
        config = null
        enabled = false
        reset()
    }

    /** Returns an ID for a deferred pull response, or null if already answered. */
    @Synchronized fun request(value: MirrorStream): Long? {
        if (stream !== value || !enabled || !pull || requests.size >= 8) {
            value.write(MirrorDataChannel.NO_FRAME)
            return null
        }
        if (blocked(value)) {
            return (++sequence).also { requests.add(it) }
        }
        val next = frames.poll()
        if (next != null) {
            send(value, next)
            return null
        }
        if (waitingForKey && requests.isEmpty()) askKey()
        return (++sequence).also { requests.add(it) }
    }

    @Synchronized fun expire(value: MirrorStream, id: Long): Boolean {
        if (stream !== value || !requests.remove(id)) return false
        value.write(MirrorDataChannel.NO_FRAME)
        if (!blocked(value) && waitingForKey && requests.isNotEmpty()) askKey()
        return true
    }

    fun encoded(data: ByteArray, isConfig: Boolean, isKey: Boolean) =
        encoded(java.nio.ByteBuffer.wrap(data), isConfig, isKey)

    @Synchronized fun encoded(source: java.nio.ByteBuffer, isConfig: Boolean, isKey: Boolean) {
        if (!isConfig) dev.carlink.launcher.HuTrace.video(true,source.remaining(),0L)
        if (!source.hasRemaining()) return
        if (isConfig) {
            val data = ByteArray(source.remaining()).also { source.get(it) }
            if (config?.contentEquals(data) != true) {
                config = data
                sentConfig = false
            }
            return
        }
        val target = stream ?: return
        if (!enabled || target.closed) return
        if (blocked(target)) return
        if (pull && waitingForKey && requests.isEmpty() && !isKey) return
        if (waitingForKey && !isKey) {
            askKey()
            return
        }
        if (pull && requests.isEmpty() && frames.size >= 2) {
            frames.clear()
            waitingForKey = true
            sentConfig = false
            if (!isKey) return
        }
        val data = ByteArray(source.remaining()).also { source.get(it) }
        waitingForKey = false
        if (!pull) {
            send(target, data)
        } else if (requests.isNotEmpty()) {
            requests.removeFirst()
            send(target, data)
        } else {
            frames.add(data)
        }
    }

    private fun blocked(target: MirrorStream): Boolean {
        val age = target.backlogAgeMs()
        if (!congested && age > 150L) {
            congested = true
            frames.clear()
            waitingForKey = true
            sentConfig = false
        } else if (congested && age <= 75L) {
            congested = false
        }
        return congested
    }

    private fun send(target: MirrorStream, data: ByteArray) {
        fun writeVideo(bytes: ByteArray) {
            dev.carlink.launcher.HuTrace.video(false,bytes.size,target.backlogAgeMs())
            if (target is SocketTransport.SocketStream) target.enqueue(bytes, minimumGapNs, pull)
            else target.write(bytes)
        }
        val headers = config
        val packet = MirrorDataChannel.frame(data)
        if (!sentConfig && headers != null) {
            writeVideo(MirrorDataChannel.frame(headers) + packet)
            sentConfig = true
        } else {
            writeVideo(packet)
        }
        if (!reported) {
            reported = true
            firstFrame()
        }
    }

    private fun askKey() {
        val now = System.nanoTime()
        if (lastKeyRequest == 0L || now - lastKeyRequest >= 150_000_000L) {
            lastKeyRequest = now
            requestKey()
        }
    }
}
