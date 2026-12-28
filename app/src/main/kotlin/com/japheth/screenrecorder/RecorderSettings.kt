package com.japheth.screenrecorder

import android.content.Context

enum class AudioMode(val label: String) {
    NONE("No audio"),
    MIC("Microphone"),
}

enum class ResolutionPreset(val label: String, val shortSidePx: Int) {
    NATIVE("Native", 0),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480),
}

object RecorderSettings {
    private const val PREFS_NAME = "screen_recorder_prefs"
    private const val KEY_AUDIO_MODE = "audio_mode"
    private const val KEY_RESOLUTION = "resolution_preset"
    private const val KEY_FPS = "fps"
    private const val KEY_BITRATE_MBPS = "bitrate_mbps"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getAudioMode(context: Context): AudioMode {
        val raw = prefs(context).getString(KEY_AUDIO_MODE, AudioMode.NONE.name)
        return runCatching { AudioMode.valueOf(raw ?: AudioMode.NONE.name) }
            .getOrDefault(AudioMode.NONE)
    }

    fun setAudioMode(context: Context, mode: AudioMode) {
        prefs(context).edit().putString(KEY_AUDIO_MODE, mode.name).apply()
    }

    fun getResolution(context: Context): ResolutionPreset {
        val raw = prefs(context).getString(KEY_RESOLUTION, ResolutionPreset.NATIVE.name)
        return runCatching { ResolutionPreset.valueOf(raw ?: ResolutionPreset.NATIVE.name) }
            .getOrDefault(ResolutionPreset.NATIVE)
    }

    fun setResolution(context: Context, preset: ResolutionPreset) {
        prefs(context).edit().putString(KEY_RESOLUTION, preset.name).apply()
    }

    fun getFps(context: Context): Int = prefs(context).getInt(KEY_FPS, 30)

    fun setFps(context: Context, fps: Int) {
        val safe = if (fps >= 60) 60 else 30
        prefs(context).edit().putInt(KEY_FPS, safe).apply()
    }

    fun getBitrateMbps(context: Context): Int = prefs(context).getInt(KEY_BITRATE_MBPS, 8)

    fun setBitrateMbps(context: Context, mbps: Int) {
        prefs(context).edit().putInt(KEY_BITRATE_MBPS, mbps.coerceIn(4, 20)).apply()
    }
}

