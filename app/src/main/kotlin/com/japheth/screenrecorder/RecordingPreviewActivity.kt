package com.japheth.screenrecorder

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.Executors

/**
 * Floating post-recording preview + action pill modeled after Samsung One UI 7's
 * screenshot toolbar (wrap-content full-aspect thumbnail + Iconsax Open/Share/Delete pill).
 * Only shown AFTER recording stops; zero UI while recording.
 */
class RecordingPreviewActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable { dismissSmooth() }
    private val thumbExecutor = Executors.newSingleThreadExecutor()
    private var videoUri: Uri? = null
    private var isDismissing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        videoUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_VIDEO_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_VIDEO_URI)
        }

        if (videoUri == null) {
            finish()
            return
        }

        window.apply {
            addFlags(
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            )
            setDimAmount(0f)
        }

        setContentView(buildUi())
        animateIn()
        scheduleAutoDismiss()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoDismissRunnable)
        thumbExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { dismissSmooth() }
        }

        val overlayColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(16), dp(16), dp(16), dp(26))
            // Edge-to-edge is enforced from API 35: keep the bar above the navigation buttons
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                view.setPadding(
                    dp(16) + bars.left,
                    dp(16) + bars.top,
                    dp(16) + bars.right,
                    maxOf(dp(26), bars.bottom + dp(12))
                )
                insets
            }
        }

        // Wrap-content rounded thumbnail preview preserving full video aspect ratio
        val thumbCard = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(88),
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
                bottomMargin = dp(12)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#FF1C1C1E"))
                setStroke(dp(1), Color.parseColor("#2EFFFFFF"))
            }
            elevation = dp(10).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                }
            }
            clipToOutline = true
            setOnClickListener { openVideo() }
        }

        val thumbImage = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            maxHeight = dp(220)
            minimumHeight = dp(64)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        thumbCard.addView(thumbImage)

        val playBadge = ImageView(this).apply {
            setImageResource(R.drawable.ic_play)
            alpha = 0.92f
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
        }
        thumbCard.addView(playBadge)

        overlayColumn.addView(thumbCard)

        // One UI 7-proportioned floating pill toolbar with Iconsax linear icons
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(27).toFloat()
                setColor(Color.parseColor("#DE1A1E24"))
                setStroke(dp(1), Color.parseColor("#1FFFFFFF"))
            }
            elevation = dp(12).toFloat()
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(54)
            )
            isClickable = true
            isFocusable = true
        }

        pill.addView(buildActionButton(R.drawable.ic_play, "Open") { openVideo() })
        pill.addView(buildActionButton(R.drawable.ic_action_share, "Share") { shareVideo() })
        pill.addView(buildActionButton(R.drawable.ic_action_delete, "Delete") { deleteVideo() })

        overlayColumn.addView(pill)

        root.addView(
            overlayColumn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        videoUri?.let { loadThumbnailAsync(it, thumbImage) }
        return root
    }

    private fun buildActionButton(iconRes: Int, description: String, onClick: () -> Unit): View {
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }

            val icon = ImageView(this@RecordingPreviewActivity).apply {
                setImageResource(iconRes)
                setColorFilter(Color.parseColor("#FFF5F5F7"))
                layoutParams = FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER)
            }
            addView(icon)
        }
    }

    private fun loadThumbnailAsync(uri: Uri, target: ImageView) {
        thumbExecutor.execute {
            val bitmap: Bitmap? = frameAfterStart(uri)
                ?: runCatching { contentResolver.loadThumbnail(uri, Size(360, 800), null) }.getOrNull()
            if (bitmap != null && !isFinishing) {
                runOnUiThread { target.setImageBitmap(bitmap) }
            }
        }
    }

    // The first frame still shows the system capture prompt closing, so look slightly later.
    private fun frameAfterStart(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            retriever.getScaledFrameAtTime(
                THUMBNAIL_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST, 360, 800
            )
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun openVideo() {
        val uri = videoUri ?: return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
        dismissSmooth()
    }

    private fun shareVideo() {
        val uri = videoUri ?: return
        runCatching {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share recording"))
        }
        dismissSmooth()
    }

    private fun deleteVideo() {
        val uri = videoUri ?: return
        val deleted = runCatching { contentResolver.delete(uri, null, null) }.getOrDefault(0)
        if (deleted > 0) {
            Toast.makeText(this, "Recording deleted", Toast.LENGTH_SHORT).show()
        }
        dismissSmooth()
    }

    private fun animateIn() {
        val content = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) ?: return
        content.alpha = 0f
        content.translationY = dp(48).toFloat()
        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220L)
            .start()
    }

    private fun scheduleAutoDismiss() {
        handler.removeCallbacks(autoDismissRunnable)
        handler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
    }

    private fun dismissSmooth() {
        if (isDismissing || isFinishing) return
        isDismissing = true
        handler.removeCallbacks(autoDismissRunnable)
        val content = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        if (content != null) {
            content.animate()
                .alpha(0f)
                .translationY(dp(36).toFloat())
                .setDuration(180L)
                .withEndAction { finishNoAnim() }
                .start()
        } else {
            finishNoAnim()
        }
    }

    private fun finishNoAnim() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val THUMBNAIL_TIME_US = 500_000L
        const val EXTRA_VIDEO_URI = "video_uri"
        private const val AUTO_DISMISS_MS = 5500L
    }
}
