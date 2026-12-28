package com.vesper.assistant.core.triggers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vesper.assistant.core.phone_control.PhoneControlTools

/**
 * Invalidates the in-memory launchable app index whenever apps are installed, updated, or removed.
 */
class PackageChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_PACKAGE_ADDED ||
            action == Intent.ACTION_PACKAGE_REMOVED ||
            action == Intent.ACTION_PACKAGE_REPLACED
        ) {
            PhoneControlTools.invalidateAppCache()
        }
    }
}
