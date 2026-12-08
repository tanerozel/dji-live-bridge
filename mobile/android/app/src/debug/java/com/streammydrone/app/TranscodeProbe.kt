package com.streammydrone.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Debug builds only: measures what re-encoding the drone's video on this phone would cost, before
 * any of it is built for real. The relay's video is decoded by the hardware decoder into an
 * OpenGL texture, drawn into the hardware encoder's input surface (a decoder cannot feed the
 * encoder's surface directly on Qualcomm phones), thinned to 30 fps and encoded at 3 Mbit/s, the
 * way a "weak connection mode" would; the encoded stream is counted and thrown away.
 *
 * Every 10 s it writes a line to files/black-box/transcode-probe.txt (and logcat, tag
 * TranscodeProbe): frame rates in and out, the app's CPU time, the phone's thermal state and
 * headroom, the battery's temperature, charge and current. Mode "monitor" writes the same line
 * without transcoding, for a baseline.
 *
 * Driven over adb while the receiver runs (DJI Fly or a test video):
 *
 *     adb shell am broadcast -n com.streammydrone.app/.TranscodeProbeReceiver \
 *         -a com.streammydrone.app.debug.TRANSCODE_PROBE --es mode transcode   # or monitor, off
 */
internal object TranscodeProbe {
    private const val TAG = "TranscodeProbe"
    private const val OUTPUT_FPS = 30
    private const val OUTPUT_BITRATE = 3_000_000
    private const val REPORT_INTERVAL_MS = 10_000L
    private const val POLL_TIMEOUT_MS = 100
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val LOST_RETRY_MS = 3_000L
    /** Decoded frames closer than this to the last one sent to the encoder are dropped (30 fps). */
    private const val MIN_FRAME_SPACING_US = 1_000_000L / OUTPUT_FPS - 3_000L

    @Volatile private var run: Run? = null

    @Synchronized
    fun set(context: Context, mode: String) {
        run?.stop()
        run = null
        if (mode == "transcode" || mode == "monitor") {
            run = Run(context.applicationContext, transcode = mode == "transcode")
        }
        Log.i(TAG, "mode $mode")
    }

    private class Run(private val context: Context, private val transcode: Boolean) {
        @Volatile private var running = true
        private val inputFrames = AtomicLong()
        private val encodedFrames = AtomicLong()
        private val encodedBytes = AtomicLong()
        private val decodedFrames = AtomicLong()
        private val pipelinesMade = AtomicLong()
        @Volatile private var lastNote = ""
        private val log = File(File(context.filesDir, "black-box").apply { mkdirs() }, "transcode-probe.txt")
        private val worker = thread(name = "transcode-probe", isDaemon = true) { if (transcode) transcodeLoop() }
        private val reporter = thread(name = "transcode-probe-report", isDaemon = true) { reportLoop() }

        fun stop() {
            running = false
            worker.interrupt()
            worker.join(2_000)
            reporter.interrupt()
            reporter.join(1_000)
        }

        // MARK: Transcoding

        /** Decoder and encoder for one video size; rebuilt when DJI Fly changes its stream. */
        private inner class Pipeline(config: AvcDecoderConfig, val width: Int, val height: Int) {
            val encoder: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            private val inputSurface: Surface
            private val gl: GlBridge
            val decoder: MediaCodec
            /** Null before the first frame (Long.MIN_VALUE would overflow the subtraction below). */
            private var lastSentUs: Long? = null
            /** Size the decoder reported, when it differs from the encoder's. */
            var decodedSize: Pair<Int, Int>? = null

            init {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, OUTPUT_BITRATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, OUTPUT_FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }
                pipelinesMade.incrementAndGet()
                lastNote = "encoder ${encoder.name} ${width}x$height"
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = encoder.createInputSurface()
                gl = GlBridge(inputSurface, width, height)
                encoder.start()
                decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val decoderFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(withStartCodes(config.sps)))
                    setByteBuffer("csd-1", ByteBuffer.wrap(withStartCodes(config.pps)))
                }
                decoder.configure(decoderFormat, gl.decoderSurface, null, 0)
                decoder.start()
            }

            /** Moves decoded frames to the encoder (at most 30 a second) and drains the encoder. */
            fun pump() {
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val index = decoder.dequeueOutputBuffer(info, 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val size = croppedSize(decoder.outputFormat)
                        lastNote = "decoded ${size.first}x${size.second}, encoder ${width}x$height"
                        if (size != width to height) decodedSize = size
                        continue
                    }
                    if (index < 0) break
                    decodedFrames.incrementAndGet()
                    val sinceLast = lastSentUs?.let { info.presentationTimeUs - it }
                    // A timeline that went back (DJI Fly reconnected) starts again.
                    val send = sinceLast == null || sinceLast < 0 || sinceLast >= MIN_FRAME_SPACING_US
                    if (send) lastSentUs = info.presentationTimeUs
                    decoder.releaseOutputBuffer(index, send)
                    if (send && !gl.draw(info.presentationTimeUs)) lastNote = "no frame from the decoder's surface"
                }
                while (true) {
                    val index = encoder.dequeueOutputBuffer(info, 0)
                    if (index < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        encodedFrames.incrementAndGet()
                        encodedBytes.addAndGet(info.size.toLong())
                    }
                    encoder.releaseOutputBuffer(index, false)
                }
            }

            fun close() {
                runCatching { decoder.stop() }
                decoder.release()
                gl.release()
                runCatching { encoder.stop() }
                encoder.release()
                inputSurface.release()
            }
        }

        private fun transcodeLoop() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            // The relay has one preview viewer: the app's own picture takes it back when it opens,
            // and then every read returns at once. Wait and take it again (DJI Fly in front, the
            // app's picture is closed, which is the case that matters).
            var session = NativeRelay.nativePreviewStart()
            var pipeline: Pipeline? = null
            var config: AvcDecoderConfig? = null
            var record: ByteArray? = null
            var size = 1920 to 1080
            var waitingForKeyframe = true
            try {
                while (running) {
                    pipeline?.pump()
                    pipeline?.decodedSize?.let { decoded ->
                        // The encoder must match the picture: start over with the real size.
                        size = decoded
                        pipeline.close()
                        pipeline = config?.let { Pipeline(it, decoded.first, decoded.second) }
                        waitingForKeyframe = true
                    }
                    val asked = SystemClock.elapsedRealtime()
                    val packet = NativeRelay.nativePreviewNext(session, POLL_TIMEOUT_MS)
                    if (packet == null) {
                        if (SystemClock.elapsedRealtime() - asked < POLL_TIMEOUT_MS / 2) {
                            lastNote = "preview taken by the app's picture"
                            Thread.sleep(LOST_RETRY_MS)
                            session = NativeRelay.nativePreviewStart()
                            record = null
                            waitingForKeyframe = true
                        }
                        continue
                    }
                    if (packet.size < 4) continue
                    val timestampMs = ByteBuffer.wrap(packet, 0, 4).int.toLong() and 0xFFFFFFFFL
                    when (val tag = parseFlvVideoTag(packet, offset = 4)) {
                        is FlvVideoTag.Config -> if (record?.contentEquals(tag.record) != true) {
                            val parsed = parseAvcConfigurationRecord(tag.record) ?: continue
                            pipeline?.close()
                            pipeline = Pipeline(parsed, size.first, size.second)
                            config = parsed
                            record = tag.record
                            waitingForKeyframe = true
                        }
                        is FlvVideoTag.Picture -> {
                            val current = pipeline ?: continue
                            val currentConfig = config ?: continue
                            if (waitingForKeyframe && !tag.keyframe) continue
                            inputFrames.incrementAndGet()
                            val index = current.decoder.dequeueInputBuffer(CODEC_TIMEOUT_US * 10)
                            if (index < 0) {
                                lastNote = "decoder input full"
                                waitingForKeyframe = true
                                continue
                            }
                            val buffer = current.decoder.getInputBuffer(index) ?: continue
                            val length = putAnnexB(tag.data, currentConfig.nalLengthSize, buffer)
                            val presentationUs = (timestampMs + tag.compositionTimeMs) * 1_000
                            current.decoder.queueInputBuffer(index, 0, length.coerceAtLeast(0), presentationUs, 0)
                            waitingForKeyframe = false
                        }
                        else -> Unit
                    }
                }
            } catch (_: InterruptedException) {
            } catch (error: Exception) {
                write("transcoding stopped: $error")
            } finally {
                NativeRelay.nativePreviewStop(session)
                pipeline?.close()
            }
        }

        // MARK: Reporting

        private fun reportLoop() {
            val power = context.getSystemService(PowerManager::class.java)
            val battery = context.getSystemService(BatteryManager::class.java)
            write("start ${if (transcode) "transcode ${OUTPUT_FPS} fps ${OUTPUT_BITRATE / 1000} kbps" else "monitor"} " +
                "on ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            val started = SystemClock.elapsedRealtime()
            var lastAt = started
            var lastCpu = Process.getElapsedCpuTime()
            var lastIn = 0L
            var lastOut = 0L
            var lastBytes = 0L
            var lastDecoded = 0L
            try {
                while (running) {
                    Thread.sleep(REPORT_INTERVAL_MS)
                    val now = SystemClock.elapsedRealtime()
                    val seconds = (now - lastAt) / 1000.0
                    val cpu = Process.getElapsedCpuTime()
                    val input = inputFrames.get()
                    val output = encodedFrames.get()
                    val bytes = encodedBytes.get()
                    val decoded = decodedFrames.get()
                    val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val temperature = (sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
                    val thermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus.toString() else "-"
                    val headroom = if (Build.VERSION.SDK_INT >= 30) "%.2f".format(power.getThermalHeadroom(10)) else "-"
                    write(
                        "t=${(now - started) / 1000}s" +
                            " in=%.1ffps out=%.1ffps out=%dkbps".format(
                                (input - lastIn) / seconds,
                                (output - lastOut) / seconds,
                                ((bytes - lastBytes) * 8 / seconds / 1000).toLong(),
                            ) +
                            " dec=%.1ffps pipelines=%d".format((decoded - lastDecoded) / seconds, pipelinesMade.get()) +
                            " cpu=%d%%".format(((cpu - lastCpu) / 10.0 / seconds).toInt()) +
                            " thermal=$thermal headroom=$headroom" +
                            " battery=${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" +
                            " temp=${temperature}C" +
                            " current=${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) / 1000}mA" +
                            if (transcode) " note=[$lastNote]" else "",
                    )
                    lastAt = now
                    lastCpu = cpu
                    lastIn = input
                    lastOut = output
                    lastBytes = bytes
                    lastDecoded = decoded
                }
            } catch (_: InterruptedException) {
            }
            write("stop")
        }

        private fun write(line: String) {
            Log.i(TAG, line)
            runCatching { log.appendText("${System.currentTimeMillis()} $line\n") }
        }
    }

    private fun croppedSize(format: MediaFormat): Pair<Int, Int> {
        val width = if (format.containsKey("crop-left") && format.containsKey("crop-right")) {
            format.getInteger("crop-right") - format.getInteger("crop-left") + 1
        } else {
            format.getInteger(MediaFormat.KEY_WIDTH)
        }
        val height = if (format.containsKey("crop-top") && format.containsKey("crop-bottom")) {
            format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
        } else {
            format.getInteger(MediaFormat.KEY_HEIGHT)
        }
        return width to height
    }
}

/**
 * Debug builds only: a decoder's output surface (an OpenGL texture) drawn into an encoder's input
 * surface, on the thread that made it.
 */
private class GlBridge(encoderSurface: Surface, private val width: Int, private val height: Int) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val eglSurface: android.opengl.EGLSurface
    private val texture: Int
    private val program: Int
    private val surfaceTexture: SurfaceTexture
    private val frames = Semaphore(0)
    private val listener = HandlerThread("transcode-probe-frames").apply { start() }
    private val matrix = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(QUAD).position(0) }
    val decoderSurface: Surface

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "eglChooseConfig" }
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent" }
        texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        program = link()
        surfaceTexture = SurfaceTexture(texture).apply {
            setDefaultBufferSize(width, height)
            setOnFrameAvailableListener({ frames.release() }, Handler(listener.looper))
        }
        decoderSurface = Surface(surfaceTexture)
    }

    /** Waits for the frame the decoder just rendered and draws it; false if none came. */
    fun draw(presentationUs: Long): Boolean {
        if (!frames.tryAcquire(FRAME_WAIT_MS, TimeUnit.MILLISECONDS)) return false
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(matrix)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        val position = GLES20.glGetAttribLocation(program, "position")
        val coordinate = GLES20.glGetAttribLocation(program, "coordinate")
        quad.position(0)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(position)
        quad.position(2)
        GLES20.glVertexAttribPointer(coordinate, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(coordinate)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "transform"), 1, false, matrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, presentationUs * 1_000)
        return EGL14.eglSwapBuffers(display, eglSurface)
    }

    fun release() {
        decoderSurface.release()
        surfaceTexture.release()
        listener.quitSafely()
        GLES20.glDeleteProgram(program)
        GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, eglSurface)
        EGL14.eglDestroyContext(display, context)
    }

    private fun link(): Int {
        fun shader(type: Int, source: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, source)
            GLES20.glCompileShader(it)
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
            GLES20.glLinkProgram(it)
        }
    }

    private companion object {
        const val EGL_RECORDABLE_ANDROID = 0x3142
        const val FRAME_WAIT_MS = 100L
        /** x, y, s, t of a full-screen strip. */
        val QUAD = floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)
        const val VERTEX = """
            attribute vec4 position;
            attribute vec4 coordinate;
            uniform mat4 transform;
            varying vec2 texel;
            void main() {
                gl_Position = position;
                texel = (transform * coordinate).xy;
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 texel;
            uniform samplerExternalOES picture;
            void main() {
                gl_FragColor = texture2D(picture, texel);
            }
        """
    }
}

/** Debug builds only: lets adb (holding DUMP) switch the TranscodeProbe. */
class TranscodeProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TranscodeProbe.set(context, intent.getStringExtra("mode") ?: "off")
    }
}
