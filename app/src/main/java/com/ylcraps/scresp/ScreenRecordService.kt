/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordService : Service() {
    companion object {
        const val ACTION_START = "com.ylcraps.scresp.START"
        const val ACTION_STOP = "com.ylcraps.scresp.STOP"
        const val ACTION_PAUSE = "com.ylcraps.scresp.PAUSE"
        const val ACTION_RESUME = "com.ylcraps.scresp.RESUME"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val EXTRA_RESOLUTION = "resolution"
        const val EXTRA_FPS = "fps"
        const val EXTRA_HEVC = "hevc"
        const val EXTRA_AUDIO_MODE = "audioMode"
        const val EXTRA_EXTREME = "extreme"
        const val CHANNEL_ID = "scresp_recording"
        private const val NOTIFICATION_ID = 34
        private const val SAVED_NOTIFICATION_ID = 35
        @Volatile var currentEngine: VideoEncoderEngine? = null
            private set
        @Volatile var currentProjection: MediaProjection? = null
            private set
        @Volatile var recordingStartedAtMillis: Long = 0
            private set
    }

    private var encoder: VideoEncoderEngine? = null
    private var projection: MediaProjection? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var finishing = false

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_PAUSE -> encoder?.setPaused(true)
            ACTION_RESUME -> encoder?.setPaused(false)
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        if (encoder != null) return
        finishing = false
        val notification = recordingNotification()
        val audioMode = intent.getStringExtra(EXTRA_AUDIO_MODE) ?: "none"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or (
                if (audioMode == "mic" || audioMode == "both") ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            )
            startForeground(
                NOTIFICATION_ID,
                notification,
                serviceType
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        try {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                ?: throw IllegalArgumentException("Missing screen capture permission data")
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection could not be created")
            currentProjection = projection
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopRecording()
                }
            }, null)
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ScReSp:Recording").apply { acquire() }
            appendLog(getString(R.string.log_recording_started, now()))
            encoder = VideoEncoderEngine(
                this,
                projection!!,
                intent.getStringExtra(EXTRA_RESOLUTION) ?: "native",
                intent.getIntExtra(EXTRA_FPS, 30),
                intent.getBooleanExtra(EXTRA_HEVC, false),
                audioMode,
                intent.getBooleanExtra(EXTRA_EXTREME, false),
                ::onRecordingStopped,
                { error ->
                    Log.e("ScReSp", "Recording error", error)
                    appendLog("ERROR: ${error.message ?: error.javaClass.simpleName}")
                    stopRecording()
                }
            ).also {
                encoder = it
                currentEngine = it
                recordingStartedAtMillis = android.os.SystemClock.elapsedRealtime()
                it.start()
            }
        } catch (error: Exception) {
            Log.e("ScReSp", "Unable to start recording", error)
            appendLog("ERROR: ${error.message ?: error.javaClass.simpleName}")
            stopRecording()
        }
    }

    private fun stopRecording() {
        encoder?.let { active ->
            encoder = null
            active.stop()
        } ?: finishService()
    }

    private fun onRecordingStopped(uri: Uri?) {
        if (uri != null) {
            appendLog(getString(R.string.log_recording_stopped, now()))
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle(getString(R.string.recording_saved))
                .setContentText(uri.lastPathSegment ?: getString(R.string.app_name))
                .setAutoCancel(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(SAVED_NOTIFICATION_ID, notification)
        }
        finishService()
    }

    private fun finishService() {
        if (finishing) return
        finishing = true
        val activeProjection = projection
        projection = null
        currentProjection = null
        currentEngine = null
        recordingStartedAtMillis = 0
        activeProjection?.stop()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun recordingNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle(getString(R.string.recording_notification))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private fun appendLog(line: String) {
        runCatching {
            openFileOutput("scresp.log", MODE_APPEND).bufferedWriter().use { writer ->
                writer.appendLine(line)
            }
        }.onFailure { Log.w("ScReSp", "Could not write app log", it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
