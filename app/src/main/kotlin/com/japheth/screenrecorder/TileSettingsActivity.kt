package com.japheth.screenrecorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * In-QuickPanel settings overlay styled after Samsung One UI 7 Quick Panel detail views
 * (Torch / Do not disturb). Invoked via android.service.quicksettings.action.QS_TILE_PREFERENCES.
 */
class TileSettingsActivity : Activity() {

    private var recordSwitch: Switch? = null
    private var statusLabel: TextView? = null
    private val audioChecks = mutableMapOf<AudioMode, ImageView>()
    private val resolutionChecks = mutableMapOf<ResolutionPreset, ImageView>()
    private val fpsChecks = mutableMapOf<Int, ImageView>()

    private val stateListener: (Boolean) -> Unit = { recording ->
        runOnUiThread {
            recordSwitch?.isChecked = recording
            statusLabel?.text = if (recording) "Recording" else "Off"
            statusLabel?.setTextColor(
                if (recording) Color.parseColor("#FFF5F5F7") else Color.parseColor("#FF8E8E93")
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.apply {
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply {
                    blurBehindRadius = 60
                }
            }
        }

        setContentView(buildUi())
        refreshSelections()
        RecorderState.addListener(stateListener)
    }

    override fun onDestroy() {
        RecorderState.removeListener(stateListener)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                RecorderSettings.setAudioMode(this, AudioMode.MIC)
            } else {
                RecorderSettings.setAudioMode(this, AudioMode.NONE)
            }
            refreshSelections()
        }
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#990A0A0C"))
            setOnClickListener { finishSmooth() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(80), dp(20), dp(48))
        }

        val title = TextView(this).apply {
            text = getString(R.string.tile_label)
            setTextColor(Color.parseColor("#FFF5F5F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(32), 0, dp(56))
        }
        column.addView(
            title,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#EB232325"))
                setStroke(dp(1), Color.parseColor("#1FFFFFFF"))
            }
            setPadding(dp(22), dp(8), dp(22), dp(6))
            isClickable = true
            isFocusable = true
        }

        // Top On/Off toggle row (matches Torch screenshot)
        card.addView(buildToggleRow())
        card.addView(buildDivider())

        // Audio source section (matches Do Not Disturb checkmark rows)
        card.addView(buildSectionHeader("Audio"))
        for (mode in AudioMode.entries) {
            card.addView(buildOptionRow(mode.label, onClick = {
                if (mode == AudioMode.MIC &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
                } else {
                    RecorderSettings.setAudioMode(this, mode)
                    refreshSelections()
                }
            }) { check -> audioChecks[mode] = check })
        }
        card.addView(buildDivider())

        // Resolution section
        card.addView(buildSectionHeader("Resolution"))
        for (preset in listOf(ResolutionPreset.NATIVE, ResolutionPreset.P1080, ResolutionPreset.P720, ResolutionPreset.P480)) {
            card.addView(buildOptionRow(preset.label, onClick = {
                RecorderSettings.setResolution(this, preset)
                refreshSelections()
            }) { check -> resolutionChecks[preset] = check })
        }
        card.addView(buildDivider())

        // Frame rate section
        card.addView(buildSectionHeader("Frame rate"))
        for (fps in listOf(30, 60)) {
            card.addView(buildOptionRow("$fps fps", onClick = {
                RecorderSettings.setFps(this, fps)
                refreshSelections()
            }) { check -> fpsChecks[fps] = check })
        }

        // Bottom Done button (matches Torch / Do Not Disturb screenshots)
        val doneBtn = TextView(this).apply {
            text = getString(R.string.settings_done)
            setTextColor(Color.parseColor("#FFF5F5F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, dp(18))
            setOnClickListener { finishSmooth() }
        }
        card.addView(
            doneBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val cardParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        column.addView(card, cardParams)

        val colParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        root.addView(column, colParams)
        return root
    }

    private fun buildToggleRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18), 0, dp(18))
        }

        val label = TextView(this).apply {
            val rec = RecorderState.isRecording
            text = if (rec) "Recording" else "Off"
            setTextColor(
                if (rec) Color.parseColor("#FFF5F5F7") else Color.parseColor("#FF8E8E93")
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        statusLabel = label

        val toggle = Switch(this).apply {
            isChecked = RecorderState.isRecording
            setOnClickListener {
                val wantRecord = isChecked
                if (wantRecord && !RecorderState.isRecording) {
                    val intent = Intent(this@TileSettingsActivity, CapturePermissionActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    }
                    startActivity(intent)
                    finishSmooth()
                } else if (!wantRecord && RecorderState.isRecording) {
                    ScreenRecordService.stop(this@TileSettingsActivity)
                }
            }
        }
        recordSwitch = toggle

        row.addView(
            label,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(
            toggle,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return row
    }

    private fun buildSectionHeader(text: String): View {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#FF9A9AA0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
        }
    }

    private fun buildOptionRow(
        label: String,
        onClick: () -> Unit,
        bindCheck: (ImageView) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#FFF2F2F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }

        val check = ImageView(this).apply {
            setImageResource(R.drawable.ic_check)
            visibility = View.INVISIBLE
        }
        bindCheck(check)

        row.addView(
            tv,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(check, LinearLayout.LayoutParams(dp(22), dp(22)))
        return row
    }

    private fun buildDivider(): View {
        return View(this).apply {
            setBackgroundColor(Color.parseColor("#24FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
    }

    private fun refreshSelections() {
        val audio = RecorderSettings.getAudioMode(this)
        audioChecks.forEach { (mode, iv) ->
            iv.visibility = if (mode == audio) View.VISIBLE else View.INVISIBLE
        }

        val res = RecorderSettings.getResolution(this)
        resolutionChecks.forEach { (preset, iv) ->
            iv.visibility = if (preset == res) View.VISIBLE else View.INVISIBLE
        }

        val fps = RecorderSettings.getFps(this)
        fpsChecks.forEach { (value, iv) ->
            iv.visibility = if (value == fps) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun finishSmooth() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val REQUEST_RECORD_AUDIO = 5001
    }
}

