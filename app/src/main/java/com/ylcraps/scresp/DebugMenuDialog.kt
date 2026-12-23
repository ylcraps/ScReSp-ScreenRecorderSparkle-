/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.BatteryManager
import android.os.Debug
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.io.File

object DebugMenuDialog {
    fun show(activity: Activity) {
        val prefs = activity.getSharedPreferences(MainActivity.PREFS, Activity.MODE_PRIVATE)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 12, 20, 8)
        }
        val details = TextView(activity).apply {
            text = codecReport()
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        body.addView(details)
        val bitrate = Button(activity).apply {
            text = activity.getString(R.string.debug_extreme)
            setOnClickListener {
                val enabled = !prefs.getBoolean(MainActivity.PREF_EXTREME, false)
                prefs.edit().putBoolean(MainActivity.PREF_EXTREME, enabled).apply()
                text = activity.getString(if (enabled) R.string.debug_extreme_enabled else R.string.debug_extreme_disabled)
            }
        }
        body.addView(bitrate)
        val telemetry = Button(activity).apply {
            text = activity.getString(R.string.debug_telemetry)
            setOnClickListener {
                val memory = Debug.MemoryInfo()
                Debug.getMemoryInfo(memory)
                val battery = activity.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.div(10f)
                val engine = ScreenRecordService.currentEngine
                text = "${activity.getString(R.string.debug_telemetry)}\n" +
                    "FPS: ${engine?.actualFps ?: 0}  •  Dropped: ${engine?.droppedFrames ?: 0}\n" +
                    "RAM: ${memory.totalPss / 1024} MB  •  Battery: ${battery ?: activity.getString(R.string.unknown)}°C"
            }
        }
        body.addView(telemetry)
        val audio = Button(activity).apply {
            text = activity.getString(R.string.debug_audio)
            setOnClickListener {
                val result = AudioCaptureEngine(activity).diagnoseSystemAudio(ScreenRecordService.currentProjection)
                text = result.detail + (result.levelDb?.let { "\nLevel: %.1f dB".format(it) } ?: "")
            }
        }
        body.addView(audio)
        val export = Button(activity).apply {
            text = activity.getString(R.string.debug_logs)
            setOnClickListener {
                val content = File(activity.filesDir, "scresp.log").takeIf { it.exists() }?.readText().orEmpty()
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, activity.getString(R.string.log_header))
                    putExtra(Intent.EXTRA_TEXT, "${activity.getString(R.string.log_header)}\n$content")
                }
                activity.startActivity(Intent.createChooser(share, activity.getString(R.string.debug_logs_shared)))
            }
        }
        body.addView(export)
        val scroll = ScrollView(activity).apply { addView(body) }
        AlertDialog.Builder(activity)
            .setTitle(R.string.debug_title)
            .setMessage(R.string.debug_hint)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
            .window?.setBackgroundDrawableResource(android.R.color.background_dark)
    }

    private fun codecReport(): String {
        val codecs = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { type ->
                type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) ||
                    type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true)
            } }
        if (codecs.isEmpty()) return "No AVC/HEVC video encoders found."
        return codecs.joinToString("\n\n") { info ->
            val type = info.supportedTypes.first {
                it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) ||
                    it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true)
            }
            val caps = info.getCapabilitiesForType(type).videoCapabilities
            val rate = caps.supportedFrameRates.upper
            "${info.name} [$type]\n" +
                "Resolution: ${caps.supportedWidths.lower}–${caps.supportedWidths.upper} × " +
                "${caps.supportedHeights.lower}–${caps.supportedHeights.upper}\n" +
                "Max FPS: $rate  •  Bitrate: ${caps.bitrateRange.lower / 1_000_000}–" +
                "${caps.bitrateRange.upper / 1_000_000} Mbps"
        }
    }
}
