package com.japheth.screenrecorder

import android.app.Activity
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * Invisible trampoline, opened from the setup link, that shows Android's own
 * "Add tile" prompt so the app never needs a launcher icon or setup screen.
 */
class AddTileActivity : Activity() {

    private var requested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requested = savedInstanceState?.getBoolean(KEY_REQUESTED) ?: false
    }

    // The system rejects the request until the app counts as foreground, so wait for focus.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || requested) return
        requested = true

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            showManualSteps()
            return
        }

        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, ScreenRecordTileService::class.java),
            getString(R.string.tile_label),
            Icon.createWithResource(this, R.drawable.ic_tile_record),
            mainExecutor
        ) { result ->
            Log.i(TAG, "Add tile result: $result")
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> finish()

                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    showMessage(R.string.add_tile_already)

                else -> showManualSteps()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_REQUESTED, requested)
    }

    private fun showManualSteps() = showMessage(R.string.add_tile_manual)

    // A dialog, because toasts are suppressed until the user allows notifications.
    private fun showMessage(messageRes: Int) {
        if (isFinishing || isDestroyed) return
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val theme = if (night) {
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        }
        AlertDialog.Builder(this, theme)
            .setTitle(R.string.app_name)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { finish() }
            .show()
    }

    companion object {
        private const val TAG = "AddTileActivity"
        private const val KEY_REQUESTED = "requested"
    }
}
