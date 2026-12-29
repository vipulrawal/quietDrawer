package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Fires immediately after an in-place QuietDrawer APK update completes so the
 * [QuietNotificationListenerService] rebinds right away, re-hydrates live deep-link
 * [android.app.PendingIntent] tokens from Android's preserved snoozed notification pool,
 * and sweeps any notifications that arrived during the update window.
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Log.i(TAG, "QuietDrawer updated in place; rebinding listener and rehydrating deep links")
        QuietNotificationListenerService.ensureConnectedAndRehydrate(context.applicationContext)
    }

    companion object {
        private const val TAG = "PackageReplacedReceiver"
    }
}
