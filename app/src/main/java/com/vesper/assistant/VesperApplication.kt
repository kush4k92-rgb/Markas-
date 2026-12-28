package com.vesper.assistant

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.vesper.assistant.core.config.CrashLogStore
import com.vesper.assistant.core.triggers.PackageChangeReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-wide Application entry point for VESPER.
 * Installs the sanitized crash ring buffer, owns an application-lifetime scope,
 * and registers dynamic package-change invalidation for fast app resolution.
 */
class VesperApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val packageChangeReceiver = PackageChangeReceiver()

    @Volatile
    private var receiverRegistered = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        CrashLogStore.install(this)
        registerPackageChangeListener()
    }

    private fun registerPackageChangeListener() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                packageChangeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        }
    }

    override fun onTerminate() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(packageChangeReceiver) }
            receiverRegistered = false
        }
        super.onTerminate()
    }

    companion object {
        @Volatile
        var instance: VesperApplication? = null
            private set
    }
}
