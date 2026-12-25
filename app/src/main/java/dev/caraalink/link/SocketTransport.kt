// Adapted from AA-Bridge; GPL-3.0.
package dev.caraalink.link

import android.os.Process
import dev.caraalink.diagnostics.DiagnosticLogger
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Over Wi-Fi Direct the car connects to plain TCP ports on the phone, with the same framing as the ADB streams.
 * Callbacks run under one lock so the channels see the single-threaded order AdbTransport gives them.
 */
class SocketTransport(
    private val logger: DiagnosticLogger,
    private val handlerFor: (service: String) -> AdbTransport.StreamHandler?,
    private val onClosed: (reason: String) -> Unit,
    private val local: java.net.InetAddress,
    private val car: java.net.InetAddress,
) : CarTransport {

    private val running = AtomicBoolean(false)
    private val servers = CopyOnWriteArrayList<ServerSocket>()
    private val streams = CopyOnWriteArrayList<SocketStream>()
    private val nextId = AtomicInteger(1)
    private val dispatch = Any()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        for (port in PORTS) {
            val server = try {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(local, port)) }
            } catch (e: IOException) {
                logger.log("listen on $port failed: ${e.message}")
                stop("Unable to listen on $port")
                return false
            }
            servers += server
            thread(name = "SocketTransport-accept-$port", isDaemon = true) { acceptLoop(server, port) }
        }
        listening = servers.size == PORTS.size
        logger.log("listening on ${servers.joinToString { it.localPort.toString() }}")
        return listening
    }

    override fun stop(reason: String) {
        dev.carlink.launcher.HuTrace.note("TCP stop caller="+Throwable().stackTrace.getOrNull(1)?.methodName)
        if (!running.compareAndSet(true, false)) return
        listening = false
        logger.log("stopping: $reason")
        servers.forEach { runCatching { it.close() } }
        streams.forEach { it.close() }
        onClosed(reason)
    }

    private fun acceptLoop(server: ServerSocket, port: Int) {
        while (running.get()) {
            val socket = try { server.accept() } catch (e: IOException) { break }
            val iface = runCatching { java.net.NetworkInterface.getByInetAddress(socket.localAddress)?.name }.getOrNull()
            if (!acceptsInterface(iface) || socket.inetAddress != car || streams.size >= 8) {
                logger.log("refused tcp:$port from ${socket.remoteSocketAddress} on $iface")
                runCatching { socket.close() }
                continue
            }
            socket.tcpNoDelay = true
            val handler = handlerFor("tcp:$port")
            logger.log("car connected to tcp:$port from ${socket.remoteSocketAddress}")
            accepted.incrementAndGet()
            if (handler == null) {
                runCatching { socket.close() }
                continue
            }
            val stream = SocketStream(nextId.getAndIncrement(), socket)
            streams += stream
            thread(name = "SocketTransport-read-$port", isDaemon = true) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
                readLoop(stream, handler, port)
            }
        }
    }

    private fun readLoop(stream: SocketStream, handler: AdbTransport.StreamHandler, port: Int) {
        synchronized(dispatch) { if (running.get()) handler.onOpen(stream) }
        val buf = ByteArray(64 * 1024)
        var reads = 0
        var reason = "car closed tcp:$port"
        try {
            val input = stream.socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) { dev.carlink.launcher.HuTrace.note("TCP EOF port=$port localClosed=${stream.closed}"); break }
                synchronized(dispatch) { handler.onData(stream, buf.copyOf(n)) }
            }
        } catch (e: Exception) {
            dev.carlink.launcher.HuTrace.note("TCP read port=$port localClosed=${stream.closed} ${e.javaClass.simpleName}")
            reason = "read failed on tcp:$port: ${e.message}"
        }
        logger.log(reason)
        stream.close()
        streams -= stream
        synchronized(dispatch) { handler.onClose(stream) }
        if (port == PXC_PORT) stop(reason)
    }

    private class Packet(val bytes: ByteArray, val interval: Long, val pull: Boolean) {
        val created = System.nanoTime()
        fun ageMs() = (System.nanoTime() - created) / 1_000_000L
    }

    inner class SocketStream(override val localId: Int, val socket: Socket) : MirrorStream {
        private val queue = java.util.concurrent.ArrayBlockingQueue<Packet>(48)
        private val capacity = java.lang.Object()
        private var pendingBytes = 0
        @Volatile private var startedWrite = 0L
        @Volatile override var closed = false
            private set

        private var deadline = 0L
        private var previousInterval = 0L

        private fun paceWrite(packet: Packet) {
            val interval = packet.interval
            if (interval == 0L) return
            val now = System.nanoTime()
            // Do not add pacing latency to frames already delayed by the wireless link.
            val budget = when {
                queue.isNotEmpty() || packet.ageMs() >= 4L -> 0L
                packet.pull -> minOf(interval / 4, 1_000_000L)
                else -> minOf(interval / 4, 4_000_000L)
            }
            val remaining = deadline - now
            val waitNs = if (previousInterval == interval && remaining in 1L..interval) {
                minOf(remaining, (budget - (now - packet.created)).coerceAtLeast(0L))
            } else 0L
            if (waitNs > 0L) java.util.concurrent.TimeUnit.NANOSECONDS.sleep(waitNs)
            val start = System.nanoTime()
            deadline = if (previousInterval == interval && kotlin.math.abs(start - deadline) < interval / 4) {
                deadline + interval
            } else start + interval
            previousInterval = interval
        }

        private val writer = thread(name = "SocketTransport-write-$localId", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            try {
                val out = socket.getOutputStream()
                while (!closed) {
                    val next = queue.take()
                    startedWrite = next.created
                    paceWrite(next)
                    if (closed) break
                    out.write(next.bytes)
                    synchronized(capacity) {
                        pendingBytes -= next.bytes.size
                        capacity.notifyAll()
                    }
                    startedWrite = 0L
                }
            } catch (_: InterruptedException) {
            } catch (e: IOException) {
                dev.carlink.launcher.HuTrace.note("TCP write id=$localId ${e.javaClass.simpleName}")
                logger.log("write failed on stream $localId: ${e.message}")
                close()
            }
        }

        override fun write(data: ByteArray) = enqueue(data, 0L, false)

        @Synchronized internal fun enqueue(data: ByteArray, interval: Long, pull: Boolean) {
            if (closed) return
            if (data.size > 8 * 1024 * 1024) {
                dev.carlink.launcher.HuTrace.note("TCP oversized id=$localId bytes=${data.size}")
                close()
                return
            }
            synchronized(capacity) {
                val limit = System.nanoTime() + 750_000_000L
                var delayed = false
                while (pendingBytes + data.size > 16 * 1024 * 1024 || queue.remainingCapacity() == 0) {
                    if (!delayed) {
                        delayed = true
                        dev.carlink.launcher.HuTrace.note("TCP pressure id=$localId port=${socket.localPort} packets=${queue.size} bytes=$pendingBytes")
                    }
                    val remaining = limit - System.nanoTime()
                    if (remaining <= 0L) {
                        dev.carlink.launcher.HuTrace.note("TCP stalled 750ms id=$localId bytes=$pendingBytes")
                        close()
                        return
                    }
                    try {
                        java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(capacity, remaining)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        close()
                        return
                    }
                }
                if (delayed) dev.carlink.launcher.HuTrace.note("TCP recovered id=$localId")
                queue.add(Packet(data, interval, pull))
                pendingBytes += data.size
            }
        }

        override fun backlogAgeMs() = maxOf(queue.peek()?.ageMs() ?: 0L, startedWrite.let { if (it == 0L) 0L else (System.nanoTime() - it) / 1_000_000 })

        override fun clearBacklog() = Unit

        @Synchronized fun close() {
            if (closed) return
            closed = true
            dev.carlink.launcher.HuTrace.note("TCP close id=$localId caller="+Throwable().stackTrace.getOrNull(1)?.methodName)
            queue.clear()
            writer.interrupt()
            runCatching { socket.close() }
        }
    }

    @Volatile var listening = false
        private set
    val accepted = AtomicInteger(0)

    companion object {
        /** The car only reaches us over Wi-Fi Direct; anyone on the phone's other networks is refused. */
        internal fun acceptsInterface(name: String?): Boolean = name?.startsWith("p2p") == true

        const val PXC_PORT = 10922
        val PORTS = listOf(PXC_PORT, 10921, 10920)


    }
}
