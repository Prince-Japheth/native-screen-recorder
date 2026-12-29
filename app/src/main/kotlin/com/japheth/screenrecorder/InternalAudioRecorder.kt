package com.japheth.screenrecorder

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Handler
import android.util.Log
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Hardware-accelerated MediaCodec + MediaMuxer recorder used for INTERNAL (phone output)
 * and BOTH (phone output + microphone mixed) audio modes.
 *
 * Uses zero-copy Surface input for H.264 video, pre-allocated PCM buffers for zero-GC audio
 * mixing, and synchronized presentation timestamps.
 */
class InternalAudioRecorder(
    private val projection: MediaProjection,
    private val fd: FileDescriptor,
    private val width: Int,
    private val height: Int,
    private val densityDpi: Int,
    private val fps: Int,
    private val videoBitrateBps: Int,
    private val includeMic: Boolean,
    private val workerHandler: Handler,
) {
    private val running = AtomicBoolean(false)
    private val muxerLock = Any()

    private var videoEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var audioEncoder: MediaCodec? = null
    private var internalRecord: AudioRecord? = null
    private var micRecord: AudioRecord? = null

    private var muxer: MediaMuxer? = null
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private var muxerEverStarted = false

    private var videoDrainThread: Thread? = null
    private var audioPumpThread: Thread? = null
    private var audioDrainThread: Thread? = null

    @Volatile
    private var baseTimeNs: Long = 0L

    @SuppressLint("MissingPermission")
    fun start() {
        val sampleRate = 44_100
        val channelMask = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, encoding)
            .coerceAtLeast(4096)
        val bufferSize = minBuf * 2

        // 1. Setup hardware H.264 video encoder with zero-copy Surface
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, videoBitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val vEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        val surface = vEnc.createInputSurface()
        vEnc.start()
        videoEncoder = vEnc
        inputSurface = surface

        // 2. Setup hardware AAC-LC audio encoder
        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferSize)
        }
        val aEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        audioEncoder = aEnc

        // 3. Setup AudioPlaybackCapture for phone output audio
        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val pcmFormat = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()

        val internal = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(captureConfig)
            .setAudioFormat(pcmFormat)
            .setBufferSizeInBytes(bufferSize)
            .build()
        internalRecord = internal

        // 4. Optional microphone AudioRecord for BOTH mode
        val mic = if (includeMic) {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelMask,
                encoding,
                bufferSize
            )
        } else {
            null
        }
        micRecord = mic

        // 5. Setup MediaMuxer writing directly to MediaStore FileDescriptor
        muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        // 6. Start VirtualDisplay mirroring into video encoder Surface
        virtualDisplay = projection.createVirtualDisplay(
            "NativeScreenRecorder",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            workerHandler
        )

        baseTimeNs = System.nanoTime()
        running.set(true)

        internal.startRecording()
        mic?.startRecording()

        videoDrainThread = Thread(::drainVideoLoop, "RecVideoDrain").apply { start() }
        audioDrainThread = Thread(::drainAudioLoop, "RecAudioDrain").apply { start() }
        audioPumpThread = Thread({ pumpAudioLoop(sampleRate, minBuf / 2) }, "RecAudioPump").apply { start() }

        Log.i(TAG, "InternalAudioRecorder started: ${width}x${height} @ ${fps}fps, includeMic=$includeMic")
    }

    /** Returns true if a valid, non-empty MP4 was written. */
    fun stop(): Boolean {
        if (!running.getAndSet(false)) return muxerEverStarted

        runCatching { videoEncoder?.signalEndOfInputStream() }
        runCatching { internalRecord?.stop() }
        runCatching { micRecord?.stop() }

        runCatching { audioPumpThread?.join(1200) }
        runCatching { audioDrainThread?.join(1200) }
        runCatching { videoDrainThread?.join(1500) }

        val hadData = muxerEverStarted

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { internalRecord?.release() }
        internalRecord = null

        runCatching { micRecord?.release() }
        micRecord = null

        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null

        runCatching { inputSurface?.release() }
        inputSurface = null

        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null

        synchronized(muxerLock) {
            if (muxerStarted) {
                runCatching { muxer?.stop() }
                    .onFailure { Log.w(TAG, "muxer.stop() failed: ${it.message}") }
                muxerStarted = false
            }
            runCatching { muxer?.release() }
            muxer = null
        }

        return hadData
    }

    private fun startMuxerIfReady() {
        synchronized(muxerLock) {
            if (!muxerStarted && videoTrackIndex >= 0 && audioTrackIndex >= 0) {
                muxer?.start()
                muxerStarted = true
                muxerEverStarted = true
            }
        }
    }

    private fun writeSample(trackIndex: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxerLock) {
            if (!muxerStarted || trackIndex < 0) return
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            runCatching { muxer?.writeSampleData(trackIndex, buffer, info) }
        }
    }

    private fun drainVideoLoop() {
        val encoder = videoEncoder ?: return
        val info = MediaCodec.BufferInfo()
        var firstVideoPtsUs = -1L
        var lastPtsUs = -1L

        while (true) {
            val outIndex = try {
                encoder.dequeueOutputBuffer(info, 10_000L)
            } catch (_: Throwable) {
                break
            }

            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!running.get()) break
                }

                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (videoTrackIndex < 0) {
                            videoTrackIndex = muxer?.addTrack(encoder.outputFormat) ?: -1
                        }
                    }
                    startMuxerIfReady()
                }

                outIndex >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIndex)
                    if (outBuf != null && info.size > 0 &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        // Rebase hardware Surface CLOCK_MONOTONIC timestamps to 0 so video and audio stay in sync
                        val rawPts = info.presentationTimeUs
                        if (firstVideoPtsUs < 0L) {
                            firstVideoPtsUs = rawPts
                        }
                        var normalizedPts = (rawPts - firstVideoPtsUs).coerceAtLeast(0L)
                        if (lastPtsUs >= 0L && normalizedPts <= lastPtsUs) {
                            normalizedPts = lastPtsUs + 1L
                        }
                        info.presentationTimeUs = normalizedPts
                        lastPtsUs = normalizedPts
                        writeSample(videoTrackIndex, outBuf, info)
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (eos) break
                }
            }
        }
    }

    private fun pumpAudioLoop(sampleRate: Int, chunkSamples: Int) {
        val internal = internalRecord ?: return
        val mic = micRecord
        val encoder = audioEncoder ?: return

        val safeChunk = chunkSamples.coerceIn(512, 2048)
        val internalBuf = ShortArray(safeChunk)
        val micBuf = if (mic != null) ShortArray(safeChunk) else null
        val mixedBytes = ByteArray(safeChunk * 2)
        var totalSamples = 0L

        while (running.get()) {
            val readInternal = internal.read(internalBuf, 0, safeChunk)
            if (readInternal <= 0) continue

            val readMic = if (mic != null && micBuf != null) {
                mic.read(micBuf, 0, readInternal).coerceAtLeast(0)
            } else {
                0
            }

            // Mix or pass through into little-endian PCM16 byte buffer (zero allocations)
            for (i in 0 until readInternal) {
                val sample = if (micBuf != null && i < readMic) {
                    val sum = internalBuf[i].toInt() + micBuf[i].toInt()
                    max(Short.MIN_VALUE.toInt(), min(Short.MAX_VALUE.toInt(), sum))
                } else {
                    internalBuf[i].toInt()
                }
                mixedBytes[i * 2] = (sample and 0xFF).toByte()
                mixedBytes[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
            }

            val inIndex = try {
                encoder.dequeueInputBuffer(10_000L)
            } catch (_: Throwable) {
                break
            }
            if (inIndex >= 0) {
                val inBuf = encoder.getInputBuffer(inIndex) ?: continue
                inBuf.clear()
                val byteCount = min(readInternal * 2, inBuf.remaining())
                inBuf.put(mixedBytes, 0, byteCount)
                val ptsUs = (totalSamples * 1_000_000L) / sampleRate
                totalSamples += (byteCount / 2)
                encoder.queueInputBuffer(inIndex, 0, byteCount, ptsUs, 0)
            }
        }

        // Send EOS so audioDrainThread exits cleanly
        runCatching {
            val eosIndex = encoder.dequeueInputBuffer(10_000L)
            if (eosIndex >= 0) {
                val ptsUs = (totalSamples * 1_000_000L) / sampleRate
                encoder.queueInputBuffer(eosIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private fun drainAudioLoop() {
        val encoder = audioEncoder ?: return
        val info = MediaCodec.BufferInfo()
        var firstAudioPtsUs = -1L
        var lastPtsUs = -1L

        while (true) {
            val outIndex = try {
                encoder.dequeueOutputBuffer(info, 10_000L)
            } catch (_: Throwable) {
                break
            }

            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!running.get()) break
                }

                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex < 0) {
                            audioTrackIndex = muxer?.addTrack(encoder.outputFormat) ?: -1
                        }
                    }
                    startMuxerIfReady()
                }

                outIndex >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIndex)
                    if (outBuf != null && info.size > 0 &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        val rawPts = info.presentationTimeUs
                        if (firstAudioPtsUs < 0L) {
                            firstAudioPtsUs = rawPts
                        }
                        var normalizedPts = (rawPts - firstAudioPtsUs).coerceAtLeast(0L)
                        if (lastPtsUs >= 0L && normalizedPts <= lastPtsUs) {
                            normalizedPts = lastPtsUs + 1L
                        }
                        info.presentationTimeUs = normalizedPts
                        lastPtsUs = normalizedPts
                        writeSample(audioTrackIndex, outBuf, info)
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (eos) break
                }
            }
        }
    }

    companion object {
        private const val TAG = "InternalAudioRecorder"
    }
}

