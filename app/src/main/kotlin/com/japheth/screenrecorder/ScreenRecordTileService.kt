package com.japheth.screenrecorder

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class ScreenRecordTileService : TileService() {

    private val stateListener: (Boolean) -> Unit = { _ ->
        refreshTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        RecorderState.addListener(stateListener)
        refreshTile()
    }

    override fun onStopListening() {
        RecorderState.removeListener(stateListener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (RecorderState.isRecording) {
            ScreenRecordService.stop(this)
            refreshTile(forceRecording = false)
            return
        }

        val intent = Intent(this, CapturePermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refreshTile(forceRecording: Boolean? = null) {
        val tile = qsTile ?: return
        val recording = forceRecording ?: RecorderState.isRecording
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.icon = Icon.createWithResource(
            this,
            if (recording) R.drawable.ic_tile_stop else R.drawable.ic_tile_record
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                if (recording) R.string.tile_subtitle_recording else R.string.tile_subtitle_idle
            )
        }
        tile.updateTile()
    }
}

