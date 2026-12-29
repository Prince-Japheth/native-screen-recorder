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
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.service.quicksettings.TileService
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordService : Service() {

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var internalAudioRecorder: InternalAudioRecorder? = null
    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var recordingStartedAtMs: Long = 0L
    @Volatile
    private var isStopping = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            scheduleStop(deleteIfEmpty = false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("RecorderWorker").apply { start() }
        workerHandler = Handler(workerThread!!.looper)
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
                isStopping = false
                startForegroundMinimal()
                workerHandler?.post { startRecordingOnWorker(resultCode, resultData) }
            }

            ACTION_STOP -> {
                scheduleStop(deleteIfEmpty = false)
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

        // Stop button opens BAL-exempt StopAndPreviewActivity directly so the
        // One UI floating preview bar always appears after stopping.
        val stopActivityIntent = Intent(this, StopAndPreviewActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        val stopPendingIntent = PendingIntent.getActivity(
            this,
            0,
            stopActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val compactView = RemoteViews(packageName, R.layout.notification_recording).apply {
            setChronometer(R.id.notif_timer, SystemClock.elapsedRealtime(), null, true)
            setOnClickPendingIntent(R.id.notif_stop_btn, stopPendingIntent)
        }

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_record)
            .setColor(0xFFFF453A.toInt())
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(compactView)
            .setCustomBigContentView(compactView)
            .build()

        val audioMode = RecorderSettings.getAudioMode(this)
        val hasRecordPermission =
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        val needsMicFgs = audioMode != AudioMode.NONE && hasRecordPermission

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (needsMicFgs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startRecordingOnWorker(resultCode: Int, resultData: Intent) {
        try {
            val mpManager = getSystemService(MediaProjectionManager::class.java)
            val projection = mpManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                Log.e(TAG, "getMediaProjection returned null")
                stopRecordingOnWorker(deleteIfEmpty = true)
                return
            }
            mediaProjection = projection
            projection.registerCallback(projectionCallback, workerHandler)

            val (width, height, density) = resolveCaptureGeometry()
            val fps = RecorderSettings.getFps(this)
            val bitrate = RecorderSettings.getBitrateBps(this)
            val audioMode = RecorderSettings.getAudioMode(this)
            val hasRecordPermission =
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED

            val uri = createPendingVideoEntry()
            if (uri == null) {
                Log.e(TAG, "Failed to create MediaStore video entry")
                stopRecordingOnWorker(deleteIfEmpty = true)
                return
            }
            outputUri = uri

            val pfd = contentResolver.openFileDescriptor(uri, "rw")
            if (pfd == null) {
                Log.e(TAG, "Failed to open MediaStore file descriptor")
                stopRecordingOnWorker(deleteIfEmpty = true)
                return
            }
            outputPfd = pfd

            val useInternalAudio =
                (audioMode == AudioMode.INTERNAL || audioMode == AudioMode.BOTH) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    hasRecordPermission

            if (useInternalAudio) {
                val worker = workerHandler ?: run {
                    stopRecordingOnWorker(deleteIfEmpty = true)
                    return
                }
                val dual = audioMode == AudioMode.BOTH
                val iar = InternalAudioRecorder(
                    projection = projection,
                    fd = pfd.fileDescriptor,
                    width = width,
                    height = height,
                    densityDpi = density,
                    fps = fps,
                    videoBitrateBps = bitrate,
                    includeMic = dual,
                    workerHandler = worker,
                )
                internalAudioRecorder = iar
                iar.start()
                recordingStartedAtMs = System.currentTimeMillis()
                RecorderState.update(true)
                requestTileRefresh()
                Log.i(TAG, "Recording started (internal audio): ${width}x${height} @ ${fps}fps, mode=$audioMode")
                return
            }

            val wantMic = audioMode == AudioMode.MIC && hasRecordPermission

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
                    setAudioChannels(1)
                    setAudioSamplingRate(44100)
                    setAudioEncodingBitRate(96_000)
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
                workerHandler
            )

            recorder.start()
            recordingStartedAtMs = System.currentTimeMillis()
            RecorderState.update(true)
            requestTileRefresh()
            Log.i(TAG, "Recording started: ${width}x${height} @ ${fps}fps, ${bitrate / 1000}kbps, mic=$wantMic")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start recording", t)
            stopRecordingOnWorker(deleteIfEmpty = true)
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

        // Align to multiples of 16 so MediaTek hardware H.264 encoders stay on zero-copy fast path
        val alignedWidth = ((rawWidth * scale).toInt() and 15.inv()).coerceAtLeast(256)
        val alignedHeight = ((rawHeight * scale).toInt() and 15.inv()).coerceAtLeast(256)
        return Triple(alignedWidth, alignedHeight, density)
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

    private fun finalizeVideoEntry(uri: Uri, delete: Boolean): Uri? {
        return try {
            if (delete) {
                contentResolver.delete(uri, null, null)
                Log.i(TAG, "Deleted incomplete recording entry")
                null
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                contentResolver.update(uri, values, null, null)
                Log.i(TAG, "Saved recording to gallery: $uri")
                uri
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to finalize MediaStore entry", t)
            null
        }
    }

    private fun scheduleStop(deleteIfEmpty: Boolean) {
        if (isStopping) return
        isStopping = true
        workerHandler?.post { stopRecordingOnWorker(deleteIfEmpty) }
    }

    private fun stopRecordingOnWorker(deleteIfEmpty: Boolean) {
        val wasRecording = RecorderState.isRecording
        RecorderState.update(false)
        requestTileRefresh()

        var shouldDelete = deleteIfEmpty
        val iar = internalAudioRecorder
        internalAudioRecorder = null
        if (iar != null) {
            val hadData = runCatching { iar.stop() }.getOrDefault(false)
            if (!hadData) shouldDelete = true
        }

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

        var savedUri: Uri? = null
        outputUri?.let { uri ->
            savedUri = finalizeVideoEntry(uri, delete = shouldDelete)
            outputUri = null
        }

        RecorderState.notifySaved(savedUri)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
            stopRecordingOnWorker(deleteIfEmpty = false)
        }
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScreenRecordService"
        private const val CHANNEL_ID = "screen_record_channel_v3"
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
