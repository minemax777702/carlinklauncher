package dev.caraalink.link

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CarbitProtocolTest {
    private class Wire : MirrorStream {
        override val localId = 1
        override val closed = false
        val packets = mutableListOf<ByteArray>()
        var age = 0L
        override fun write(data: ByteArray) { packets.add(data) }
        override fun backlogAgeMs() = age
        override fun clearBacklog() = error("Must not truncate wire frames")
    }

    private fun capture() = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(1920).putShort(720).putInt(0).putInt(2).putInt(0).putShort(0).putShort(0)
        .putInt(4_194_304).array()

    private fun request(type: Int, body: ByteArray = ByteArray(0)) =
        ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(type.toShort()).putShort(body.size.toShort()).putInt(0).put(body).array()

    @Test fun captureAndFragmentedControl() {
        var config: CaptureConfig? = null
        val host = object : MirrorHost {
            override fun onCaptureConfig(value: CaptureConfig): Boolean { config = value; return true }
            override fun onStartVideo() = true
            override fun onTouch(action: Int, x: Int, y: Int) = Unit
            override fun onKey(key: Int) = Unit
            override fun onDataStreamOpen(stream: MirrorStream) = Unit
            override fun onDataStreamClosed(stream: MirrorStream) = Unit
            override fun onFrameRequested(stream: MirrorStream) = Unit
        }
        val channel = MirrorControlChannel(host)
        val wire = Wire()
        channel.onOpen(wire)
        val message = request(0x10, capture())
        channel.onData(wire, message.copyOfRange(0, 9))
        assertTrue(wire.packets.isEmpty())
        channel.onData(wire, message.copyOfRange(9, message.size) + request(0x70))
        assertEquals(1920, config!!.encodeWidth)
        assertEquals(720, config!!.encodeHeight)
        assertEquals(0x11, wire.packets[0][0].toInt())
        assertEquals(0x71, wire.packets[1][0].toInt())
        channel.onData(wire, request(0x10, ByteArray(10)))
        assertEquals(0x7F05, ByteBuffer.wrap(wire.packets.last()).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
    }

    @Test fun pullWaitsForKeyAndSendsHeadersBeforeFrame() {
        val wire = Wire()
        val relay = FrameRelay({}, {})
        relay.configure(true)
        relay.open(wire)
        relay.start()
        val token = relay.request(wire)!!
        relay.encoded(byteArrayOf(7, 8), true, false)
        relay.encoded(byteArrayOf(1), false, false)
        assertTrue(wire.packets.isEmpty())
        relay.encoded(byteArrayOf(5), false, true)
        assertArrayEquals(MirrorDataChannel.frame(byteArrayOf(7, 8)) + MirrorDataChannel.frame(byteArrayOf(5)), wire.packets.single())
        assertFalse(relay.expire(wire, token))
    }

    @Test fun pullTimeoutIsAnsweredExactlyOnce() {
        val wire = Wire()
        val relay = FrameRelay({}, {})
        relay.configure(true)
        relay.open(wire)
        relay.start()
        val a = relay.request(wire)!!
        val b = relay.request(wire)!!
        assertTrue(relay.expire(wire, a))
        assertFalse(relay.expire(wire, a))
        assertTrue(relay.expire(wire, b))
        assertEquals(2, wire.packets.size)
        wire.packets.forEach { assertArrayEquals(ByteArray(4), it) }
    }

    @Test fun pushUsesOnlyTheRemainingEncoderBuffer() {
        val wire = Wire()
        val relay = FrameRelay({}, {})
        relay.configure(false)
        relay.open(wire)
        relay.start()
        relay.encoded(byteArrayOf(7, 8), true, false)
        val source = ByteBuffer.wrap(byteArrayOf(9, 5, 6, 9)).apply { position(1); limit(3) }
        relay.encoded(source, false, true)
        assertArrayEquals(
            MirrorDataChannel.frame(byteArrayOf(7, 8)) + MirrorDataChannel.frame(byteArrayOf(5, 6)),
            wire.packets.single(),
        )
        assertEquals(3, source.position())
    }

    @Test fun queuedPullFrameSurvivesEncoderBufferReuse() {
        val wire = Wire()
        val relay = FrameRelay({}, {})
        relay.configure(true)
        relay.open(wire)
        relay.start()
        val data = byteArrayOf(5, 6)
        relay.encoded(ByteBuffer.wrap(data), false, true)
        data.fill(0)
        assertNull(relay.request(wire))
        assertArrayEquals(MirrorDataChannel.frame(byteArrayOf(5, 6)), wire.packets.single())
    }

    @Test fun pushRecoversAtKeyWithoutTruncatingBacklog() {
        val wire = Wire()
        val relay = FrameRelay({}, {})
        relay.configure(false)
        relay.open(wire)
        relay.start()
        relay.encoded(byteArrayOf(5), false, true)
        wire.age = 200
        relay.encoded(byteArrayOf(1), false, false)
        wire.age = 0
        relay.encoded(byteArrayOf(1), false, false)
        assertEquals(1, wire.packets.size)
        relay.encoded(byteArrayOf(5), false, true)
        assertEquals(2, wire.packets.size)
    }
}
