package com.omalexy.watchbridge

import java.util.concurrent.CopyOnWriteArrayList

object WatchState {
    @Volatile var connected = false
    @Volatile var unlocked = false
    @Volatile var bridgeEnabled = true
    @Volatile var screenStreaming = false
    @Volatile var hostName = ""
    @Volatile var hostIp = ""
    @Volatile var discoveredHost = ""
    @Volatile var discoveredIp = ""
    @Volatile var discoveredFp = ""
    @Volatile var discoveredPort = 45921
    @Volatile var statusText = "Idle"
    @Volatile var lastKey = ""
    @Volatile var accessibilityReady = false
    @Volatile var projectionReady = false
    @Volatile var recordingVoice = false
    @Volatile var watchIp = ""
    @Volatile var setupPin = ""

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun notifyChanged() {
        for (l in listeners) {
            l()
        }
    }
}
