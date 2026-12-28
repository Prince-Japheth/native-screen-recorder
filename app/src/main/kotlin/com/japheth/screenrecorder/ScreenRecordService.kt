package com.japheth.screenrecorder

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.service.quicksettings.TileService
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var recordingStartedAtMs: Long = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopRecordingAndFinish(deleteIfEmpty = false)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (RecorderState.isRecording) return START_NOT_STICKY
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = getParcelableIntent(intent)
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundMinimal()
                startRecording(resultCode, resultData)
            }

            ACTION_STOP -> {
                stopRecordingAndFinish(deleteIfEmpty = false)
            }

            else -> {
                if (!RecorderState.isRecording) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun getParcelableIntent(intent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }

    private fun startForegroundMinimal() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)

        val stopIntent = Intent(this, ScreenRecordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_record)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setOngoing(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setWhen(System.currentTimeMillis())
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(R.drawable.ic_tile_stop, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startRecording(resultCode: Int, resultData: Intent) {
        try {
            val mpManager = getSystemService(MediaProjectionManager::class.java)
            val projection = mpManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                Log.e(TAG, "getMediaProjection returned null")
                stopRecordingAndFinish(deleteIfEmpty = true)
                return
            }
            mediaProjection = projection
            projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))

            val (width, height, density) = resolveCaptureGeometry()
            val fps = RecorderSettings.getFps(this)
            val bitrate = RecorderSettings.getBitrateMbps(this) * 1_000_000
            val wantMic = RecorderSettings.getAudioMode(this) == AudioMode.MIC &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

            val uri = createPendingVideoEntry()
            if (uri == null) {
                Log.e(TAG, "Failed to create MediaStore video entry")
                stopRecordingAndFinish(deleteIfEmpty = true)
                return
            }
            outputUri = uri

            val pfd = contentResolver.openFileDescriptor(uri, "rw")
            if (pfd == null) {
                Log.e(TAG, "Failed to open MediaStore file descriptor")
                stopRecordingAndFinish(deleteIfEmpty = true)
                return
            }
            outputPfd = pfd

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                if (wantMic) {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                }
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(pfd.fileDescriptor)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(width, height)
                setVideoFrameRate(fps)
                setVideoEncodingBitRate(bitrate)
                if (wantMic) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(44100)
                    setAudioEncodingBitRate(128_000)
                }
                prepare()
            }
            mediaRecorder = recorder

            virtualDisplay = projection.createVirtualDisplay(
                "NativeScreenRecorder",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface,
                null,
                null
            )

            recorder.start()
            recordingStartedAtMs = System.currentTimeMillis()
            RecorderState.update(true)
            requestTileRefresh()
            Log.i(TAG, "Recording started: ${width}x${height} @ ${fps}fps, mic=$wantMic")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start recording", t)
            stopRecordingAndFinish(deleteIfEmpty = true)
        }
    }

    private fun resolveCaptureGeometry(): Triple<Int, Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        val rawWidth: Int
        val rawHeight: Int
        val density: Int

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            rawWidth = bounds.width()
            rawHeight = bounds.height()
            density = resources.displayMetrics.densityDpi
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            rawWidth = metrics.widthPixels
            rawHeight = metrics.heightPixels
            density = metrics.densityDpi
        }

        val preset = RecorderSettings.getResolution(this)
        val targetShort = preset.shortSidePx
        val shortSide = minOf(rawWidth, rawHeight)

        val scale = if (targetShort > 0 && targetShort < shortSide) {
            targetShort.toFloat() / shortSide.toFloat()
        } else {
            1f
        }

        val evenWidth = ((rawWidth * scale).toInt() and 1.inv()).coerceAtLeast(240)
        val evenHeight = ((rawHeight * scale).toInt() and 1.inv()).coerceAtLeast(240)
        return Triple(evenWidth, evenHeight, density)
    }

    private fun createPendingVideoEntry(): Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "Screen_Recording_$stamp.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Screen recordings")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
    }

    private fun finalizeVideoEntry(uri: Uri, delete: Boolean) {
        try {
            if (delete) {
                contentResolver.delete(uri, null, null)
                Log.i(TAG, "Deleted incomplete recording entry")
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                contentResolver.update(uri, values, null, null)
                Log.i(TAG, "Saved recording to gallery: $uri")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to finalize MediaStore entry", t)
        }
    }

    private fun stopRecordingAndFinish(deleteIfEmpty: Boolean) {
        val wasRecording = RecorderState.isRecording
        RecorderState.update(false)
        requestTileRefresh()

        var shouldDelete = deleteIfEmpty
        val recorder = mediaRecorder
        mediaRecorder = null
        if (recorder != null) {
            try {
                if (wasRecording) {
                    recorder.stop()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "MediaRecorder.stop() threw: ${t.message}")
                shouldDelete = true
            } finally {
                runCatching { recorder.reset() }
                runCatching { recorder.release() }
            }
        }

        if (wasRecording && System.currentTimeMillis() - recordingStartedAtMs < 350L) {
            shouldDelete = true
        }

        virtualDisplay?.let {
            runCatching { it.release() }
            virtualDisplay = null
        }

        mediaProjection?.let {
            runCatching { it.unregisterCallback(projectionCallback) }
            runCatching { it.stop() }
            mediaProjection = null
        }

        outputPfd?.let {
            runCatching { it.close() }
            outputPfd = null
        }

        outputUri?.let { uri ->
            finalizeVideoEntry(uri, delete = shouldDelete)
            if (!shouldDelete) {
                launchPostRecordingPreview(uri)
            }
            outputUri = null
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun launchPostRecordingPreview(uri: Uri) {
        runCatching {
            val previewIntent = Intent(this, RecordingPreviewActivity::class.java).apply {
                putExtra(RecordingPreviewActivity.EXTRA_VIDEO_URI, uri)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(previewIntent)
        }.onFailure { t ->
            Log.w(TAG, "Unable to open post-recording preview: ${t.message}")
        }
    }

    private fun requestTileRefresh() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, ScreenRecordTileService::class.java)
            )
        }
    }

    override fun onDestroy() {
        if (RecorderState.isRecording || mediaRecorder != null || mediaProjection != null) {
            stopRecordingAndFinish(deleteIfEmpty = false)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScreenRecordService"
        private const val CHANNEL_ID = "screen_record_channel_v2"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.japheth.screenrecorder.ACTION_START"
        const val ACTION_STOP = "com.japheth.screenrecorder.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun stop(context: Context) {
            val intent = Intent(context, ScreenRecordService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}

