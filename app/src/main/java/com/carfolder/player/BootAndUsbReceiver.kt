package com.carfolder.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Boot and USB-mount auto-play. A receiver may not sleep, so it starts the service at once and
 * the service applies the startup delay while already in the foreground.
 */
class BootAndUsbReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val prefs = PlayerPreferences(context)
        if (!prefs.autoPlay || prefs.rootUri == null) return

        val start = Intent(context, PlaybackService::class.java).setAction(PlaybackService.ACTION_AUTOPLAY)
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(start) else context.startService(start)
        } catch (e: IllegalStateException) {
            // Android 12+ may refuse on MEDIA_MOUNTED without the battery optimization exemption.
            Log.w("BootAndUsbReceiver", "Background start refused", e)
        }
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MEDIA_MOUNTED,
        )
    }
}
