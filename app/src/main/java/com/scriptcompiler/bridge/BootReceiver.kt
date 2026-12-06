package com.scriptcompiler.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        if (prefs.getBoolean(BridgeService.KEY_ENABLED, false)) runCatching { BridgeService.start(context) }
    }
}
