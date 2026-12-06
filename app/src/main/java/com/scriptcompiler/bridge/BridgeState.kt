package com.scriptcompiler.bridge

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

object BridgeState {
    @Volatile
    var running = false
        private set

    @Volatile
    var error: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun set(running: Boolean, error: String? = null) {
        this.running = running
        this.error = error
        main.post { listeners.forEach { it() } }
    }

    fun addListener(listener: () -> Unit) = listeners.add(listener)

    fun removeListener(listener: () -> Unit) = listeners.remove(listener)
}
