// Adapted from AA-Bridge (GPL-3.0); see THIRD_PARTY.md.
package dev.caraalink.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface

/**
 * Surface-input H.264 encoder. Whatever is drawn to [inputSurface] (our car
 * home screen or Android Auto) comes out as Annex-B NAL units,
 * which is what the head unit's mirror data channel carries.
 */
class CarVideoEncoder(
    val width: Int,
    val height: Int,
    private val fps: Int,
    private val bitRate: Int,
    private val onFrame: (data: java.nio.ByteBuffer, isConfig: Boolean, isKey: Boolean) -> Unit,
    /** The session log file; some phones (vivo) cut off the app's logcat seconds after launch. */
    private val log: (String) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val thread = try {
        HandlerThread("CarVideoEncoder", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
    } catch (failure: Throwable) {
        runCatching { codec.release() }
        throw failure
    }
    lateinit var inputSurface: Surface
        private set
    @Volatile private var released = false

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            // Repeating every frame interval can slip copies between AA's frames and overflow the pull queue.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 3)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, maxOf(150_000L, 1_000_000L / fps))
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            // 1920-wide frames exceed Level 3.1. QDLink 1.9.8 switches to 4.0 there too.
            val level = if (maxOf(width, height) >= 1920) MediaCodecInfo.CodecProfileLevel.AVCLevel4 else MediaCodecInfo.CodecProfileLevel.AVCLevel31
            setInteger(MediaFormat.KEY_LEVEL, level)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            // No KEY_PRIORITY / KEY_OPERATING_RATE / QTI low-latency: 1.2.0 added them and two users' encoders
            // then never output a frame, so the car hung on initializing. 1.1.1 ran without them.
        }
        val callback = object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (released) { runCatching { codec.releaseOutputBuffer(index, false) }; return }
                try {
                    val buf = codec.getOutputBuffer(index)
                    if (buf != null && info.size > 0) {
                        buf.limit(info.offset + info.size)
                        buf.position(info.offset)
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        onFrame(buf, isConfig, isKey)
                    }
                } catch (e: Exception) {
                    if (!released) onFailure("Encoder output failed: $e")
                } finally {
                    runCatching { codec.releaseOutputBuffer(index, false) }
                }
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                if (!released) onFailure("Encoder error: ${e.diagnosticInfo}")
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                log("encoder format: $format")
                val config = (0..1).mapNotNull { format.getByteBuffer("csd-$it")?.duplicate()?.let { b -> ByteArray(b.remaining()).also { b.get(it) } } }
                    .fold(ByteArray(0)) { all, bytes -> all + bytes }
                if (config.isNotEmpty() && !released) onFrame(java.nio.ByteBuffer.wrap(config), true, false)
            }
        }
        val handler = Handler(thread.looper)
        codec.setCallback(callback, handler)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Some encoders reject the baseline/level/low-latency hints; retry plain.
            log("encoder configure with hints failed, retrying plain: $e")
            listOf(MediaFormat.KEY_MAX_FPS_TO_ENCODER, MediaFormat.KEY_PROFILE, MediaFormat.KEY_LEVEL, MediaFormat.KEY_MAX_B_FRAMES, MediaFormat.KEY_LATENCY).forEach { format.removeKey(it) }
            codec.reset()
            codec.setCallback(callback, handler)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = codec.createInputSurface()
        codec.start()
        log("encoder started: ${codec.name} hardware=${codec.codecInfo.isHardwareAccelerated} ${width}x$height ${fps}fps ${bitRate}bps")
    }

    fun preferInteractiveRate(active: Boolean) {
        if (released || android.os.Build.VERSION.SDK_INT < 30 || fps <= 24) return
        runCatching {
            inputSurface.setFrameRate(if (active) fps.toFloat() else 24f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
    }

    fun requestKeyFrame() {
        if (released) return
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    @Synchronized fun release() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
        if (::inputSurface.isInitialized) runCatching { inputSurface.release() }
        thread.quitSafely()
    }
}
