package com.japheth.screenrecorder

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Invisible BAL-exempt trampoline launched directly from the QS tile or the notification Stop
 * button. Triggers ScreenRecordService.stop(), waits briefly for the finalized MediaStore URI,
 * then immediately shows the One UI-style RecordingPreviewActivity.
 */
class StopAndPreviewActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var handled = false

    private val savedListener: (Uri?) -> Unit = { uri ->
        runOnUiThread {
            if (!handled) {
                handled = true
                handler.removeCallbacks(timeoutRunnable)
                openPreviewOrFinish(uri)
            }
        }
    }

    private val timeoutRunnable = Runnable {
        if (!handled) {
            handled = true
            finishSilently()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        RecorderState.addSavedListener(savedListener)
        handler.postDelayed(timeoutRunnable, 2500L)

        if (RecorderState.isRecording) {
            ScreenRecordService.stop(this)
        } else {
            val recent = RecorderState.lastSavedUri
            if (recent != null) {
                handled = true
                handler.removeCallbacks(timeoutRunnable)
                openPreviewOrFinish(recent)
            } else {
                finishSilently()
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeoutRunnable)
        RecorderState.removeSavedListener(savedListener)
        super.onDestroy()
    }

    private fun openPreviewOrFinish(uri: Uri?) {
        if (uri != null) {
            val preview = Intent(this, RecordingPreviewActivity::class.java).apply {
                putExtra(RecordingPreviewActivity.EXTRA_VIDEO_URI, uri)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(preview)
        }
        finishSilently()
    }

    private fun finishSilently() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}

