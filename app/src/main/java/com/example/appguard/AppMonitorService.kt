package com.example.appguard

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class AppMonitorService : AccessibilityService(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var blockedPackages: Set<String> = emptySet()

    private val lastBlockTimeMs = HashMap<String, Long>()
    private val protectedPackages = HashSet<String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        refreshProtectedPackages()
        blockedPackages = AppGuardPrefs.getBlockedPackages(this)
        AppGuardPrefs.prefs(this).registerOnSharedPreferenceChangeListener(this)
        ensureNotificationChannel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty() || pkg in protectedPackages) return
        if (pkg !in blockedPackages) return

        val now = SystemClock.elapsedRealtime()
        val last = lastBlockTimeMs[pkg] ?: 0L
        if (now - last < BLOCK_DEBOUNCE_MS) return
        lastBlockTimeMs[pkg] = now

        performGlobalAction(GLOBAL_ACTION_HOME)
        showBlockedFeedback(pkg)
    }

    override fun onInterrupt() {
        // Required override; no persistent state to release here.
    }

    override fun onDestroy() {
        AppGuardPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(this)
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        blockedPackages = AppGuardPrefs.getBlockedPackages(this)
    }

    private fun refreshProtectedPackages() {
        protectedPackages.clear()
        protectedPackages.add(packageName)
        protectedPackages.add("android")
        protectedPackages.add("com.android.settings")
        protectedPackages.add("com.android.systemui")

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        resolved?.activityInfo?.packageName?.let { protectedPackages.add(it) }
    }

    private fun showBlockedFeedback(blockedPkg: String) {
        val message = getString(R.string.blocked_toast_message)
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }

        val canNotify = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        if (canNotify) {
            val nm = getSystemService(NotificationManager::class.java)
            val notification = NotificationCompat.Builder(this, BLOCK_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(message)
                .setContentText("Intercepted launch attempt: $blockedPkg")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .build()
            nm?.notify(BLOCK_NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(BLOCK_CHANNEL_ID)
        if (existing == null) {
            val channel = NotificationChannel(
                BLOCK_CHANNEL_ID,
                "App Block Alerts",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Alerts shown when a blocked app attempts to open."
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val BLOCK_DEBOUNCE_MS = 800L
        private const val BLOCK_CHANNEL_ID = "appguard_block_alerts"
        private const val BLOCK_NOTIFICATION_ID = 2001

        fun isServiceEnabled(context: Context): Boolean {
            val expected = ComponentName(context, AppMonitorService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component == expected) {
                    return true
                }
            }
            return false
        }
    }
}
