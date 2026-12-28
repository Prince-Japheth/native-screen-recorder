package com.japheth.screenrecorder

import android.net.Uri
import java.util.concurrent.CopyOnWriteArraySet

object RecorderState {
    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var lastSavedUri: Uri? = null
        private set

    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private val savedListeners = CopyOnWriteArraySet<(Uri?) -> Unit>()

    fun update(recording: Boolean) {
        if (isRecording == recording) return
        isRecording = recording
        listeners.forEach { it(recording) }
    }

    fun notifySaved(uri: Uri?) {
        lastSavedUri = uri
        savedListeners.forEach { it(uri) }
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    fun addSavedListener(listener: (Uri?) -> Unit) {
        savedListeners.add(listener)
    }

    fun removeSavedListener(listener: (Uri?) -> Unit) {
        savedListeners.remove(listener)
    }
}
