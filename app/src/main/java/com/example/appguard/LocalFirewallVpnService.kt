package com.example.appguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class LocalFirewallVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    private val isDrainRunning = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopFirewall()
                return START_NOT_STICKY
            }
            ACTION_REFRESH, ACTION_START, null -> {
                AppGuardPrefs.setVpnEnabled(this, true)
                isServiceRunning = true
                rebuildTunnel()
                return START_STICKY
            }
            else -> return START_STICKY
        }
    }

    override fun onRevoke() {
        AppGuardPrefs.setVpnEnabled(this, false)
        stopFirewall()
        super.onRevoke()
    }

    override fun onDestroy() {
        teardownInterface()
        isServiceRunning = false
        super.onDestroy()
    }

    private fun rebuildTunnel() {
        val validBlockedPackages = getValidBlockedPackages()
        promoteToForeground(validBlockedPackages.size)

        // Never establish a tunnel without addAllowedApplication(), otherwise Android routes
        // ALL device traffic into the sinkhole when blockedPackages is empty.
        if (validBlockedPackages.isEmpty()) {
            teardownInterface()
            return
        }

        val builder = Builder()
            .setSession("AppGuard Local Firewall")
            .addAddress("10.88.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addAddress("fd00:88::1", 128)
            .addRoute("::", 0)
            .setMtu(1500)
            .setBlocking(true)
            .setMetered(false)

        var addedCount = 0
        for (pkg in validBlockedPackages) {
            try {
                builder.addAllowedApplication(pkg)
                addedCount++
            } catch (_: PackageManager.NameNotFoundException) {
                // Skip uninstalled packages.
            }
        }

        if (addedCount == 0) {
            teardownInterface()
            return
        }

        val newInterface = try {
            builder.establish()
        } catch (_: IllegalStateException) {
            null
        } catch (_: SecurityException) {
            null
        }

        if (newInterface == null) {
            teardownInterface()
            AppGuardPrefs.setVpnEnabled(this, false)
            stopSelf()
            return
        }

        teardownInterface()
        vpnInterface = newInterface
        startSinkholeDrain(newInterface)
    }

    private fun getValidBlockedPackages(): List<String> {
        val blocked = AppGuardPrefs.getBlockedPackages(this)
        if (blocked.isEmpty()) return emptyList()

        return blocked.filter { pkg ->
            pkg != packageName && isPackageInstalled(pkg)
        }.sorted()
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(pkg, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun startSinkholeDrain(pfd: ParcelFileDescriptor) {
        isDrainRunning.set(true)
        drainThread = Thread({
            val buffer = ByteArray(32767)
            try {
                FileInputStream(pfd.fileDescriptor).use { input ->
                    while (isDrainRunning.get() && !Thread.currentThread().isInterrupted) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        // Intentionally drop every outbound packet locally (sinkhole).
                    }
                }
            } catch (_: IOException) {
                // Expected when interface is closed during refresh or shutdown.
            }
        }, "AppGuard-VpnSinkhole").apply {
            isDaemon = true
            start()
        }
    }

    private fun teardownInterface() {
        isDrainRunning.set(false)
        drainThread?.interrupt()
        drainThread = null
        try {
            vpnInterface?.close()
        } catch (_: IOException) {
        } finally {
            vpnInterface = null
        }
    }

    private fun stopFirewall() {
        teardownInterface()
        isServiceRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promoteToForeground(blockedCount: Int) {
        val notification = buildNotification(blockedCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(blockedCount: Int): Notification {
        val text = if (blockedCount == 0) {
            "Active in standby (0 apps blocked)"
        } else {
            "Blocking background network for $blockedCount app(s)"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("AppGuard Local Firewall")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AppGuard Local Firewall",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent status for the local-only sinkhole VPN firewall."
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_START = "com.example.appguard.action.START_VPN"
        const val ACTION_REFRESH = "com.example.appguard.action.REFRESH_VPN"
        const val ACTION_STOP = "com.example.appguard.action.STOP_VPN"

        private const val CHANNEL_ID = "appguard_local_vpn"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        fun start(context: Context) {
            AppGuardPrefs.setVpnEnabled(context, true)
            val intent = Intent(context, LocalFirewallVpnService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun refreshIfRunning(context: Context) {
            if (!isServiceRunning && !AppGuardPrefs.isVpnEnabled(context)) return
            if (prepare(context) != null) return
            val intent = Intent(context, LocalFirewallVpnService::class.java).apply {
                action = ACTION_REFRESH
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            AppGuardPrefs.setVpnEnabled(context, false)
            if (!isServiceRunning) return
            val intent = Intent(context, LocalFirewallVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
