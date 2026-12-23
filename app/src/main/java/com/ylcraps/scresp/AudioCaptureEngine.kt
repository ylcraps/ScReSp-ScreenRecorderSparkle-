/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

internal class MuxerCoordinator(
    private val muxer: android.media.MediaMuxer,
    private val expectedTracks: Int
) {
    private val startLatch = CountDownLatch(1)
    @Volatile
    private var ready = false
    @Volatile
    private var aborted = false
    private var tracksAdded = 0

    @Synchronized
    fun addTrack(format: MediaFormat): Int {
        check(!ready && !aborted) { "Cannot add a track after muxer startup" }
        val track = muxer.addTrack(format)
        tracksAdded++
        if (tracksAdded == expectedTracks) {
            muxer.start()
            ready = true
            startLatch.countDown()
        }
        return track
    }

    fun write(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo): Boolean {
        startLatch.await()
        return synchronized(this) {
            if (aborted) false else {
                muxer.writeSampleData(track, buffer, info)
                true
            }
        }
    }

    @Synchronized
    fun isReady(): Boolean = ready

    @Synchronized
    fun abort() {
        aborted = true
        startLatch.countDown()
    }
}

class AudioCaptureEngine(private val context: Context) {
    data class DiagnosticResult(val available: Boolean, val levelDb: Float?, val detail: String)

    private var systemRecord: AudioRecord? = null
    private var microphoneRecord: AudioRecord? = null
    private var encoder: MediaCodec? = null
    private var muxerCoordinator: MuxerCoordinator? = null
    private var audioTrack = -1
    private var inputThread: Thread? = null
    private var outputThread: Thread? = null
    private val running = AtomicBoolean(false)

    internal fun prepareAndStart(projection: MediaProjection?, mode: String, coordinator: MuxerCoordinator) {
        require(mode in setOf("system", "mic", "both")) { "Audio mode must be system, mic, or both" }
        muxerCoordinator = coordinator
        if (mode == "system" || mode == "both") {
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { "System audio capture requires Android 10+" }
            val activeProjection = projection ?: throw IllegalStateException("MediaProjection is unavailable for audio capture")
            systemRecord = buildPlaybackRecord(activeProjection)
        }
        if (mode == "mic" || mode == "both") {
            check(microphoneAvailable()) { context.getString(R.string.audio_permission_required) }
            microphoneRecord = buildMicrophoneRecord()
        }
        val mime = MediaFormat.MIMETYPE_AUDIO_AAC
        val format = MediaFormat.createAudioFormat(mime, SAMPLE_RATE, CHANNEL_COUNT).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, INPUT_BUFFER_BYTES)
        }
        val codec = MediaCodec.createEncoderByType(mime)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        encoder = codec
        try {
            systemRecord?.startRecording()
            microphoneRecord?.startRecording()
            running.set(true)
            outputThread = Thread(::drainOutput, "ScReSp-AudioEncoder").apply { start() }
            inputThread = Thread(::feedEncoder, "ScReSp-AudioCapture").apply { start() }
        } catch (error: Throwable) {
            running.set(false)
            releaseRecords()
            try { codec.stop() } catch (_: RuntimeException) { }
            codec.release()
            encoder = null
            throw error
        }
    }

    fun stop() {
        running.set(false)
        stopRecord(systemRecord)
        stopRecord(microphoneRecord)
        if (Thread.currentThread() !== inputThread) inputThread?.join(1500)
        if (Thread.currentThread() !== outputThread) outputThread?.join(2500)
        try { encoder?.stop() } catch (_: RuntimeException) { }
        try { encoder?.release() } catch (_: RuntimeException) { }
        encoder = null
        releaseRecords()
    }

    private fun feedEncoder() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val primary = systemRecord ?: microphoneRecord
        val secondary = if (systemRecord != null && microphoneRecord != null) microphoneRecord else null
        val firstSamples = ShortArray(SAMPLES_PER_READ)
        val secondSamples = if (secondary != null) ShortArray(SAMPLES_PER_READ) else null
        var timestampUs = 0L
        try {
            while (running.get()) {
                val count = primary?.read(firstSamples, 0, firstSamples.size) ?: break
                if (count <= 0) continue
                if (secondary != null && secondSamples != null) {
                    val secondCount = secondary.read(secondSamples, 0, minOf(count, secondSamples.size))
                    val usable = minOf(count, secondCount.coerceAtLeast(0))
                    for (i in 0 until usable) {
                        firstSamples[i] = (firstSamples[i].toInt() + secondSamples[i].toInt())
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                }
                val codec = encoder ?: break
                val inputIndex = codec.dequeueInputBuffer(10_000)
                if (inputIndex < 0) continue
                val input = codec.getInputBuffer(inputIndex) ?: continue
                input.clear()
                val shorts = input.asShortBuffer()
                shorts.put(firstSamples, 0, count)
                val bytes = count * Short.SIZE_BYTES
                val presentationTime = timestampUs
                timestampUs += (count / CHANNEL_COUNT) * 1_000_000L / SAMPLE_RATE
                codec.queueInputBuffer(inputIndex, 0, bytes, presentationTime, 0)
            }
        } catch (error: IllegalStateException) {
            if (running.get()) throw error
        } finally {
            encoder?.let { codec ->
                var index = codec.dequeueInputBuffer(10_000)
                while (index < 0) index = codec.dequeueInputBuffer(10_000)
                codec.queueInputBuffer(index, 0, 0, timestampUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private fun drainOutput() {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val codec = encoder ?: break
            val index = try { codec.dequeueOutputBuffer(info, 10_000) } catch (_: IllegalStateException) { break }
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    audioTrack = muxerCoordinator?.addTrack(codec.outputFormat) ?: -1
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (info.size > 0 && buffer != null && audioTrack >= 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxerCoordinator?.write(audioTrack, buffer, info)
                    }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                    if (end) break
                }
            }
        }
    }

    private fun buildPlaybackRecord(projection: MediaProjection): AudioRecord {
        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = captureFormat()
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, INPUT_CHANNEL_MASK, PCM_ENCODING)
        check(minBuffer > 0) { "System audio buffer configuration is unsupported" }
        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer * 2, INPUT_BUFFER_BYTES))
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()
            .also { check(it.state == AudioRecord.STATE_INITIALIZED) { "System audio recorder could not initialize" } }
    }

    private fun buildMicrophoneRecord(): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, INPUT_CHANNEL_MASK, PCM_ENCODING)
        check(minBuffer > 0) { "Microphone buffer configuration is unsupported" }
        return AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(captureFormat())
            .setBufferSizeInBytes(maxOf(minBuffer * 2, INPUT_BUFFER_BYTES))
            .build()
            .also { check(it.state == AudioRecord.STATE_INITIALIZED) { "Microphone recorder could not initialize" } }
    }

    private fun captureFormat() = AudioFormat.Builder()
        .setEncoding(PCM_ENCODING)
        .setSampleRate(SAMPLE_RATE)
        .setChannelMask(INPUT_CHANNEL_MASK)
        .build()

    private fun releaseRecords() {
        systemRecord?.release()
        microphoneRecord?.release()
        systemRecord = null
        microphoneRecord = null
    }

    private fun stopRecord(record: AudioRecord?) {
        if (record?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            try { record.stop() } catch (_: IllegalStateException) { }
        }
    }

    fun diagnoseSystemAudio(projection: MediaProjection?): DiagnosticResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return DiagnosticResult(false, null, context.getString(R.string.debug_audio_api))
        }
        if (projection == null) {
            return DiagnosticResult(false, null, context.getString(R.string.permission_required))
        }
        var recorder: AudioRecord? = null
        return try {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = captureFormat()
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, INPUT_CHANNEL_MASK, PCM_ENCODING)
            if (minBuffer <= 0) return DiagnosticResult(false, null, "AudioRecord buffer unavailable")
            recorder = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuffer * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                return DiagnosticResult(false, null, "AudioRecord initialization failed")
            }
            val samples = ShortArray(minBuffer.coerceAtMost(8192) / 2)
            recorder.startRecording()
            val count = recorder.read(samples, 0, samples.size)
            if (count <= 0) DiagnosticResult(true, null, "Capture is ready; no eligible playback was detected")
            else {
                var sum = 0.0
                for (i in 0 until count) sum += samples[i].toDouble() * samples[i].toDouble()
                val rms = sqrt(sum / count) / Short.MAX_VALUE
                val db = (20.0 * log10(rms.coerceAtLeast(1.0e-6))).toFloat()
                DiagnosticResult(true, db, "System playback capture is available")
            }
        } catch (error: SecurityException) {
            DiagnosticResult(false, null, error.message ?: "Audio capture permission denied")
        } catch (error: IllegalArgumentException) {
            DiagnosticResult(false, null, error.message ?: "Audio capture is not supported")
        } finally {
            recorder?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    try { it.stop() } catch (_: IllegalStateException) { }
                }
                it.release()
            }
        }
    }

    fun microphoneAvailable(): Boolean = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val CHANNEL_COUNT = 2
        private const val INPUT_CHANNEL_MASK = AudioFormat.CHANNEL_IN_STEREO
        private const val PCM_ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val AUDIO_BITRATE = 320_000
        private const val INPUT_BUFFER_BYTES = 16_384
        private const val SAMPLES_PER_READ = 4096
    }
}
