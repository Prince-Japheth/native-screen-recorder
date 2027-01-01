package com.japheth.screenrecorder

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * In-QuickPanel settings overlay styled after Samsung One UI 7 Quick Panel detail views
 * (Torch / Do not disturb). Invoked via android.service.quicksettings.action.QS_TILE_PREFERENCES.
 */
class TileSettingsActivity : Activity() {

    private var toggleContainer: FrameLayout? = null
    private var toggleThumb: View? = null
    private var statusLabel: TextView? = null
    private val audioChecks = mutableMapOf<AudioMode, ImageView>()
    private val resolutionChecks = mutableMapOf<ResolutionPreset, ImageView>()
    private val fpsChecks = mutableMapOf<Int, ImageView>()
    private var pendingAudioMode: AudioMode? = null

    private val stateListener: (Boolean) -> Unit = { recording ->
        runOnUiThread { updateToggleUi(recording) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.apply {
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply {
                    blurBehindRadius = 80
                }
            }
        }

        setContentView(buildUi())
        updateToggleUi(RecorderState.isRecording)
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
            val target = pendingAudioMode ?: AudioMode.MIC
            pendingAudioMode = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                RecorderSettings.setAudioMode(this, target)
            } else {
                RecorderSettings.setAudioMode(this, AudioMode.NONE)
            }
            refreshSelections()
        }
    }

    private fun buildUi(): View {
        val isLandscape = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#C70A0A0D"))
            setOnClickListener { finishSmooth() }
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(
                dp(20),
                if (isLandscape) dp(24) else dp(64),
                dp(20),
                if (isLandscape) dp(24) else dp(44)
            )
            setOnClickListener { finishSmooth() }
        }

        val title = TextView(this).apply {
            text = getString(R.string.tile_label)
            setTextColor(Color.parseColor("#FFF5F5F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isLandscape) 26f else 34f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, if (isLandscape) dp(4) else dp(12), 0, if (isLandscape) dp(18) else dp(44))
        }
        column.addView(
            title,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val maxCardWidth = minOf(resources.displayMetrics.widthPixels - dp(40), dp(420))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#F5222224"))
                setStroke(dp(1), Color.parseColor("#24FFFFFF"))
            }
            setPadding(dp(22), dp(6), dp(22), dp(4))
            isClickable = true
            isFocusable = true
        }

        // Top On/Off toggle row (matches One UI Torch screenshot)
        card.addView(buildToggleRow())
        card.addView(buildDivider())

        // Audio source section (matches Do Not Disturb checkmark rows)
        card.addView(buildSectionHeader("Audio"))
        for (mode in AudioMode.entries) {
            card.addView(buildOptionRow(mode.label, onClick = {
                if (mode.requiresRecordPermission &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    pendingAudioMode = mode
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
        for (preset in listOf(
            ResolutionPreset.NATIVE,
            ResolutionPreset.P1080,
            ResolutionPreset.P720,
            ResolutionPreset.P480
        )) {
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

        card.addView(buildDivider())

        // Google Play requires the privacy policy to be reachable from inside the app
        card.addView(buildOptionRow(getString(R.string.settings_privacy), onClick = { openPrivacyPolicy() }) {})

        // Bottom Done button (matches Torch / Do Not Disturb screenshots)
        val doneBtn = TextView(this).apply {
            text = getString(R.string.settings_done)
            setTextColor(Color.parseColor("#FFF5F5F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(16))
            setOnClickListener { finishSmooth() }
        }
        card.addView(
            doneBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        column.addView(
            card,
            LinearLayout.LayoutParams(maxCardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        scroll.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scroll,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        return root
    }

    private fun openPrivacyPolicy() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, PRIVACY_URL, Toast.LENGTH_LONG).show()
        }
    }

    private fun buildToggleRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(16))
            isClickable = true
            isFocusable = true
            setOnClickListener { onToggleClicked() }
        }

        val label = TextView(this).apply {
            text = "Off"
            setTextColor(Color.parseColor("#FF8E8E93"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        statusLabel = label

        // Clean custom One UI 7 pill switch (no legacy OFF/ON text)
        val track = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(26))
        }
        val thumb = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        }
        track.addView(thumb)
        toggleContainer = track
        toggleThumb = thumb

        row.addView(
            label,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(track)
        return row
    }

    private fun onToggleClicked() {
        if (RecorderState.isRecording) {
            ScreenRecordService.stop(this)
            updateToggleUi(false)
        } else {
            val intent = Intent(this, CapturePermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(intent)
            finishSmooth()
        }
    }

    private fun updateToggleUi(recording: Boolean) {
        statusLabel?.text = if (recording) "Recording" else "Off"
        statusLabel?.setTextColor(
            if (recording) Color.parseColor("#FFF5F5F7") else Color.parseColor("#FF8E8E93")
        )
        toggleContainer?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(13).toFloat()
            setColor(if (recording) Color.parseColor("#FF3E91FF") else Color.parseColor("#FF636366"))
        }
        val lp = toggleThumb?.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.gravity = (if (recording) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        toggleThumb?.layoutParams = lp
    }

    private fun buildSectionHeader(text: String): View {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#FF9A9AA0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(11), 0, dp(2))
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
            setPadding(0, dp(11), 0, dp(11))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#FFF2F2F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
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
                bottomMargin = dp(2)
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
        private const val PRIVACY_URL = "https://alvistech.vercel.app/quick-tile/privacy"
    }
}
