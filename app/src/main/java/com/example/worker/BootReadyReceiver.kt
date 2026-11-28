package com.example.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.util.EdgeNotificationHelper

/**
 * Ensures notification channels and the Nightly 4:00 AM WorkManager grading & calibration
 * schedule are automatically restored after device reboot or app update.
 */
class BootReadyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            try {
                EdgeNotificationHelper.ensureChannel(context.applicationContext)
                GradingCalibrationWorker.enqueueNightly4AmWork(context.applicationContext)
                Log.d(TAG, "Restored ZeroBias 4 AM grading worker on $action")
            } catch (e: Exception) {
                Log.w(TAG, "Deferred boot initialization on $action: ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "BootReadyReceiver"
    }
}
