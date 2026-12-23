/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.setPadding
import com.ylcraps.scresp.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    companion object {
        const val ACTION_OVERLAY_START = "com.ylcraps.scresp.OVERLAY_START"
        const val PREFS = "scresp_preferences"
        const val PREF_EXTREME = "extreme_bitrate"
        private const val PREF_THEME = "light_theme"
        private const val PREF_LANGUAGE = "language"
    }

    private lateinit var binding: ActivityMainBinding
    private var authorClicks = 0
    private var lastAuthorClick = 0L
    private lateinit var startButton: Button
    private var selectedResolution = "native"
    private var selectedFps = 30
    private var selectedHevc = false
    private var selectedAudioMode = "none"
    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenRecordService::class.java).apply {
                action = ScreenRecordService.ACTION_START
                putExtra(ScreenRecordService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenRecordService.EXTRA_RESULT_DATA, result.data)
                putExtra(ScreenRecordService.EXTRA_RESOLUTION, selectedResolution)
                putExtra(ScreenRecordService.EXTRA_FPS, selectedFps)
                putExtra(ScreenRecordService.EXTRA_HEVC, selectedHevc)
                putExtra(ScreenRecordService.EXTRA_AUDIO_MODE, selectedAudioMode)
                putExtra(ScreenRecordService.EXTRA_EXTREME, getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_EXTREME, false))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            startButton.text = getString(R.string.record_stop)
            startButton.setOnClickListener { stopRecording() }
            Toast.makeText(this, R.string.recording_started, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, R.string.permission_required, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val language = prefs.getString(PREF_LANGUAGE, "") ?: ""
        if (language.isNotEmpty()) AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
        AppCompatDelegate.setDefaultNightMode(
            if (prefs.getBoolean(PREF_THEME, false)) AppCompatDelegate.MODE_NIGHT_NO
            else AppCompatDelegate.MODE_NIGHT_YES
        )
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.starfield.setLightMode(prefs.getBoolean(PREF_THEME, false))
        buildInterface()
        requestNotificationPermission()
        if (intent?.action == ACTION_OVERLAY_START) {
            binding.root.post { requestScreenCapture() }
        }
    }

    private fun buildInterface() {
        val content = binding.content
        content.removeAllViews()
        val light = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_THEME, false)
        val foreground = if (light) 0xFF172447.toInt() else 0xFFF4F6FF.toInt()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleColumn.addView(text("ScReSp", 28f, foreground, true))
        titleColumn.addView(text(getString(R.string.tagline), 13f, if (light) 0xFF435477.toInt() else 0xFFA8B0CC.toInt()))
        header.addView(titleColumn, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(button(if (light) getString(R.string.theme_dark) else getString(R.string.theme_light)) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_THEME, !light).apply()
            recreate()
        })
        header.addView(button("RU / EN") { showLanguageMenu() })
        content.addView(header)

        content.addView(text(getString(R.string.settings_title), 20f, foreground, true).apply {
            setPadding(0, dp(24), 0, dp(10))
        })
        addSelector(content, R.string.quality, listOf(
            getString(R.string.quality_native), getString(R.string.quality_2k), getString(R.string.quality_4k)
        )) { index ->
            selectedResolution = listOf("native", "2k", "4k")[index]
        }
        addSelector(content, R.string.frame_rate, listOf(30, 60, 90, 120).map { resources.getString(R.string.fps_label, it) }) { index ->
            selectedFps = listOf(30, 60, 90, 120)[index]
        }
        addSelector(content, R.string.codec, listOf(getString(R.string.codec_avc), getString(R.string.codec_hevc))) {
            selectedHevc = it == 1
        }
        addSelector(content, R.string.audio_mode, listOf(
            getString(R.string.audio_none), getString(R.string.audio_system),
            getString(R.string.audio_mic), getString(R.string.audio_both)
        )) { index ->
            selectedAudioMode = listOf("none", "system", "mic", "both")[index]
        }

        val buttonPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        startButton = button(getString(R.string.record_start)) { requestScreenCapture() }.apply {
            textSize = 17f
            setPadding(dp(12))
        }
        buttonPanel.addView(startButton, LinearLayout.LayoutParams(-1, dp(58)))
        buttonPanel.addView(button(getString(R.string.overlay_enable)) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        buttonPanel.addView(button(getString(R.string.battery_optimize)) { requestBatteryExemption() })
        content.addView(glassCard(buttonPanel, light))
        content.addView(text(getString(R.string.overlay), 13f, if (light) 0xFF52617D.toInt() else 0xFF9BA7C6.toInt()).apply {
            setPadding(0, dp(10), 0, dp(0))
        })

        val author = text(getString(R.string.author), 13f, if (light) 0xFF334F83.toInt() else 0xFFA9B9EA.toInt())
        author.gravity = Gravity.CENTER
        author.setPadding(0, dp(20), 0, dp(14))
        author.setOnClickListener { onAuthorTap() }
        author.setOnLongClickListener {
            showAbout()
            true
        }
        content.addView(author)
        content.addView(button(getString(R.string.about)) { showAbout() })
    }

    private fun addSelector(parent: LinearLayout, labelId: Int, options: List<String>, selected: (Int) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(getString(labelId), 14f, if (isLight()) 0xFF263B67.toInt() else 0xFFD4D9F0.toInt(), true))
            val spinner = Spinner(this@MainActivity)
            spinner.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            spinner.setSelection(0)
            spinner.onItemSelectedListener = SimpleItemSelectedListener { position -> selected(position) }
            addView(spinner)
        }
        parent.addView(glassCard(row, isLight()))
    }

    private fun glassCard(inner: View, light: Boolean): LinearLayout =
        LinearLayout(this).apply {
            setPadding(dp(14))
            setBackgroundColor(if (light) 0xDDFBFCFF.toInt() else 0xAA151A30.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(if (light) 0xDDFBFCFF.toInt() else 0xAA151A30.toInt())
                setStroke(dp(1), if (light) 0x667B9ACB else 0x887D68D9.toInt())
            }
            addView(inner, LinearLayout.LayoutParams(-1, -2))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
            }
        }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
        }

    private fun onAuthorTap() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAuthorClick > 1800) authorClicks = 0
        lastAuthorClick = now
        authorClicks++
        when (authorClicks) {
            4, 5, 6 -> Toast.makeText(this, getString(R.string.debug_clicks, 7 - authorClicks), Toast.LENGTH_SHORT).show()
            7 -> {
                authorClicks = 0
                Toast.makeText(this, R.string.debug_unlocked, Toast.LENGTH_SHORT).show()
                DebugMenuDialog.show(this)
            }
        }
    }

    private fun showLanguageMenu() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.language)
            .setItems(arrayOf("Русский (RU)", "English (EN)")) { _, which ->
                val language = if (which == 0) "ru" else "en"
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_LANGUAGE, language).apply()
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
            }
            .show()
    }

    private fun showAbout() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.about)
            .setMessage(R.string.about_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun requestScreenCapture() {
        if ((selectedAudioMode == "mic" || selectedAudioMode == "both") &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 71)
            return
        }
        showCaptureConfirmation()
    }

    private fun showCaptureConfirmation() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.permission_title)
            .setMessage(R.string.permission_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> projectionLauncher.launch(manager.createScreenCaptureIntent()) }
            .show()
    }

    @Deprecated("Use the permission contract API")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 71) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                showCaptureConfirmation()
            } else {
                Toast.makeText(this, R.string.audio_permission_required, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopRecording() {
        startService(Intent(this, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_STOP))
        startButton.text = getString(R.string.record_start)
        startButton.setOnClickListener { requestScreenCapture() }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 72)
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val power = getSystemService(POWER_SERVICE) as PowerManager
            if (!power.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun isLight() = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_THEME, false)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

private class SimpleItemSelectedListener(private val onSelected: (Int) -> Unit) :
    android.widget.AdapterView.OnItemSelectedListener {
    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) =
        onSelected(position)
    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
}
