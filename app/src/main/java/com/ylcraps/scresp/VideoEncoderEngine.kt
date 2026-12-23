/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.content.ContentValues
import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import android.view.WindowManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class VideoEncoderEngine(
    private val context: Context,
    private val projection: MediaProjection,
    private val resolution: String,
    private val fps: Int,
    private val useHevc: Boolean,
    private val audioMode: String,
    private val extremeBitrate: Boolean,
    private val onStopped: (Uri?) -> Unit,
    private val onError: (Throwable) -> Unit
) {
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var display: VirtualDisplay? = null
    private var muxer: MediaMuxer? = null
    private var muxerCoordinator: MuxerCoordinator? = null
    private var audioCapture: AudioCaptureEngine? = null
    private var outputDescriptor: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null
    private var videoTrack = -1
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    @Volatile private var paused = false
    @Volatile var encodedFrames: Long = 0
        private set
    @Volatile var droppedFrames: Long = 0
        private set
    @Volatile var actualFps: Int = 0
        private set

    fun start() {
        try {
            val size = screenSize()
            val mime = if (useHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val encoderName = MediaCodecListCompat.findEncoder(mime)
                ?: throw IllegalStateException(context.getString(R.string.codec_unavailable))
            val encoder = MediaCodec.createByCodecName(encoderName)
            val capabilities = encoder.codecInfo.getCapabilitiesForType(mime).videoCapabilities
            val requested = requestedSize(size)
            val requestedFps = fps.coerceAtMost(capabilities.supportedFrameRates.upper.toInt().coerceAtLeast(1))
            val chosen = if (capabilities.areSizeAndRateSupported(requested.x, requested.y, requestedFps.toDouble())) {
                requested
            } else {
                val max = capabilities.supportedWidths.upper
                val height = (max.toFloat() * size.y / size.x).toInt().coerceAtMost(capabilities.supportedHeights.upper)
                Point(max - (max % 2), height - (height % 2))
            }
            val actualFps = requestedFps.coerceAtMost(capabilities.supportedFrameRates.upper.toInt())
            val pixelsPerSecond = chosen.x.toLong() * chosen.y * actualFps
            val desiredBitrate = if (extremeBitrate) {
                (pixelsPerSecond * 0.18).toLong().coerceIn(150_000_000L, 200_000_000L)
            } else {
                (pixelsPerSecond * 0.12).toLong().coerceIn(8_000_000L, 120_000_000L)
            }
            val bitrate = desiredBitrate.coerceIn(
                capabilities.bitrateRange.lower.toLong(),
                capabilities.bitrateRange.upper.toLong()
            )
            val format = MediaFormat.createVideoFormat(mime, chosen.x, chosen.y).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate.toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, actualFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) setInteger(MediaFormat.KEY_OPERATING_RATE, actualFps)
                if (extremeBitrate) {
                    val wantedProfile = if (useHevc) MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
                    else MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
                    if (encoder.codecInfo.getCapabilitiesForType(mime).profileLevels.any { it.profile == wantedProfile }) {
                        setInteger(MediaFormat.KEY_PROFILE, wantedProfile)
                    }
                }
            }
            outputUri = createOutput()
            val descriptor = context.contentResolver.openFileDescriptor(outputUri!!, "rw")
                ?: throw IllegalStateException("Could not open video output")
            outputDescriptor = descriptor
            muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val coordinator = MuxerCoordinator(muxer!!, if (audioMode == "none") 1 else 2)
            muxerCoordinator = coordinator
            if (audioMode != "none") {
                audioCapture = AudioCaptureEngine(context).also {
                    it.prepareAndStart(projection, audioMode, coordinator)
                }
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = encoder.createInputSurface()
            encoder.start()
            codec = encoder
            display = projection.createVirtualDisplay(
                "ScReSp-Capture", chosen.x, chosen.y,
                context.resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface, null, null
            )
            if (display == null) throw IllegalStateException("Could not create screen display")
            running.set(true)
            drainThread = Thread(::drainOutput, "ScReSp-VideoEncoder").apply { start() }
        } catch (error: Throwable) {
            muxerCoordinator?.abort()
            onError(error)
            stop()
        }
    }

    fun setPaused(value: Boolean) {
        paused = value
        display?.surface = if (value) null else surface
    }

    fun stop() {
        if (!stopRequested.compareAndSet(false, true)) return
        audioCapture?.stop()
        audioCapture = null
        if (muxerCoordinator?.isReady() != true) muxerCoordinator?.abort()
        try {
            codec?.signalEndOfInputStream()
        } catch (_: IllegalStateException) {
            running.set(false)
        }
        if (Thread.currentThread() !== drainThread) drainThread?.join(2500)
        running.set(false)
        try { display?.release() } catch (_: RuntimeException) { }
        display = null
        try { codec?.stop() } catch (_: RuntimeException) { }
        try { codec?.release() } catch (_: RuntimeException) { }
        codec = null
        surface?.release()
        surface = null
        try {
            if (muxerCoordinator?.isReady() == true) muxer?.stop()
        } catch (_: RuntimeException) { }
        try { muxer?.release() } catch (_: RuntimeException) { }
        muxer = null
        try { outputDescriptor?.close() } catch (_: java.io.IOException) { }
        outputDescriptor = null
        val muxerStarted = muxerCoordinator?.isReady() == true
        if (!muxerStarted) outputUri?.let { context.contentResolver.delete(it, null, null) }
        outputUri?.let { uri ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, values, null, null)
            }
        }
        onStopped(if (muxerStarted) outputUri else null)
    }

    private fun drainOutput() {
        val info = MediaCodec.BufferInfo()
        var framesAtLastSecond = 0L
        var fpsStarted = System.currentTimeMillis()
        while (running.get()) {
            val encoder = codec ?: break
            val index = try { encoder.dequeueOutputBuffer(info, 10_000) } catch (_: IllegalStateException) { break }
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (muxerCoordinator?.isReady() == true) {
                        onError(IllegalStateException("Encoder changed output format after muxer start"))
                        break
                    }
                    videoTrack = muxerCoordinator?.addTrack(encoder.outputFormat) ?: -1
                }
                index >= 0 -> {
                    val buffer = encoder.getOutputBuffer(index)
                    if (info.size > 0 && buffer != null && muxerCoordinator?.isReady() == true) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        try {
                            muxerCoordinator?.write(videoTrack, buffer, info)
                            encodedFrames++
                            val now = System.currentTimeMillis()
                            if (now - fpsStarted >= 1000L) {
                                actualFps = (encodedFrames - framesAtLastSecond).toInt()
                                framesAtLastSecond = encodedFrames
                                fpsStarted = now
                            }
                        } catch (error: RuntimeException) {
                            onError(error)
                        }
                    }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(index, false)
                    if (end) break
                }
            }
        }
        running.set(false)
    }

    private fun screenSize(): Point {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return Point().also { wm.defaultDisplay.getRealSize(it) }
    }

    private fun requestedSize(screen: Point): Point {
        val target = when (resolution) {
            "2k" -> 2560
            "4k" -> 3840
            else -> screen.x
        }
        val scale = target.toFloat() / screen.x
        return Point((screen.x * scale).toInt().coerceAtLeast(2) / 2 * 2,
            (screen.y * scale).toInt().coerceAtLeast(2) / 2 * 2)
    }

    private fun createOutput(): Uri {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ScReSp_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ScReByYlcraps")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        return context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create video in MediaStore")
    }
}

private object MediaCodecListCompat {
    fun findEncoder(mime: String): String? =
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
            .codecInfos.firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }?.name
}
