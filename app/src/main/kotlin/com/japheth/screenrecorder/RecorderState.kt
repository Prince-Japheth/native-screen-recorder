package com.japheth.screenrecorder

import java.util.concurrent.CopyOnWriteArraySet

object RecorderState {
    @Volatile
    var isRecording: Boolean = false
        private set

    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    fun update(recording: Boolean) {
        if (isRecording == recording) return
        isRecording = recording
        listeners.forEach { it(recording) }
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }
}

