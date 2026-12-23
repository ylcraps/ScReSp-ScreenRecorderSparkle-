/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color

class FloatingOverlayService : AccessibilityService() {
    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null
    private var recording = false
    private var paused = false
    private var timerLabel: TextView? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerTick = object : Runnable {
        override fun run() {
            val started = ScreenRecordService.recordingStartedAtMillis
            val elapsedSeconds = if (started == 0L) 0L else (SystemClock.elapsedRealtime() - started) / 1000L
            timerLabel?.text = "%02d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60)
            timerHandler.postDelayed(this, 1000L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        showOverlay()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = hideOverlay()

    private fun showOverlay() {
        if (panel != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 8)
            setBackgroundColor(0xDD15182A.toInt())
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
        }
        timerLabel = TextView(this).apply {
            setTextColor(0xFFB8C6FF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
        }
        val button = Button(this).apply {
            text = getString(R.string.record_start)
            setOnClickListener {
                recording = ScreenRecordService.currentEngine != null
                if (!recording) {
                    startActivity(Intent(this@FloatingOverlayService, MainActivity::class.java)
                        .setAction(MainActivity.ACTION_OVERLAY_START)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                } else {
                    val action = if (paused) ScreenRecordService.ACTION_RESUME else ScreenRecordService.ACTION_PAUSE
                    startService(Intent(this@FloatingOverlayService, ScreenRecordService::class.java).setAction(action))
                    paused = !paused
                    text = if (paused) getString(R.string.record_resume) else getString(R.string.record_pause)
                }
            }
        }
        val stop = Button(this).apply {
            text = getString(R.string.record_stop)
            setOnClickListener {
                if (ScreenRecordService.currentEngine == null) return@setOnClickListener
                startService(Intent(this@FloatingOverlayService, ScreenRecordService::class.java)
                    .setAction(ScreenRecordService.ACTION_STOP))
                recording = false
                paused = false
                button.text = getString(R.string.record_start)
            }
        }
        root.addView(title)
        root.addView(timerLabel)
        root.addView(button)
        root.addView(stop)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = 12
        }
        panel = root
        windowManager?.addView(root, params)
        timerHandler.post(timerTick)
    }

    private fun hideOverlay() {
        timerHandler.removeCallbacks(timerTick)
        panel?.let { windowManager?.removeView(it) }
        panel = null
        timerLabel = null
    }

    override fun onDestroy() {
        hideOverlay()
        super.onDestroy()
    }
}
