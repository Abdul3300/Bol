package com.example.appguard

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.TextUtils

object AppScanner {

    fun scanInstalledApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val blockedSet = AppGuardPrefs.getBlockedPackages(context)
        val isDeviceOwner = DeviceOwnerHelper.isDeviceOwner(context)

        val accessibilityDeclared = queryAccessibilityPackages(pm)
        val accessibilityEnabled = getEnabledAccessibilityPackages(context)
        val deviceAdminDeclared = queryDeviceAdminPackages(pm)
        val deviceAdminActive = getActiveDeviceAdminPackages(context)

        val packages = getAllInstalledPackages(pm)
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager

        val result = ArrayList<AppEntry>(packages.size)
        for (pkgInfo in packages) {
            val appInfo = pkgInfo.applicationInfo ?: continue
            val pkgName = pkgInfo.packageName
            if (pkgName == selfPkg) continue

            val isHardFrozen = isDeviceOwner && DeviceOwnerHelper.isPackageFrozen(context, pkgName)
            val isInstalledFlag = (appInfo.flags and ApplicationInfo.FLAG_INSTALLED) != 0
            if (!isInstalledFlag && !isHardFrozen) continue

            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

            val risks = ArrayList<String>(3)
            var hasActiveRisk = false

            // 1. Check SYSTEM_ALERT_WINDOW (Display over other apps)
            val overlayStatus = inspectOverlayPermission(pkgInfo, appInfo, appOps)
            if (overlayStatus != null) {
                risks.add(overlayStatus.first)
                if (overlayStatus.second) hasActiveRisk = true
            }

            // 2. Check AccessibilityService capability / active status
            if (pkgName in accessibilityEnabled) {
                risks.add("Accessibility (ACTIVE)")
                hasActiveRisk = true
            } else if (pkgName in accessibilityDeclared) {
                risks.add("Accessibility (Declared)")
            }

            // 3. Check Device Admin capability / active status
            if (pkgName in deviceAdminActive) {
                risks.add("Device Admin (ACTIVE)")
                hasActiveRisk = true
            } else if (pkgName in deviceAdminDeclared) {
                risks.add("Device Admin (Declared)")
            }

            val label = try {
                appInfo.loadLabel(pm).toString().ifBlank { pkgName }
            } catch (_: Exception) {
                pkgName
            }

            val icon = try {
                appInfo.loadIcon(pm)
            } catch (_: Exception) {
                pm.defaultActivityIcon
            }

            result.add(
                AppEntry(
                    appName = label,
                    packageName = pkgName,
                    icon = icon,
                    isSystemApp = isSystem,
                    isBlocked = pkgName in blockedSet,
                    isHardFrozen = isHardFrozen,
                    riskFlags = risks,
                    hasActiveHighRisk = hasActiveRisk
                )
            )
        }

        return result.sortedWith(
            compareByDescending<AppEntry> { it.isBlocked }
                .thenByDescending { it.isHardFrozen }
                .thenBy { it.appName.lowercase() }
        )
    }

    private fun getAllInstalledPackages(pm: PackageManager): List<PackageInfo> {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }
    }

    private fun inspectOverlayPermission(
        pkgInfo: PackageInfo,
        appInfo: ApplicationInfo,
        appOps: AppOpsManager?
    ): Pair<String, Boolean>? {
        val requested = pkgInfo.requestedPermissions ?: return null
        val index = requested.indexOf(Manifest.permission.SYSTEM_ALERT_WINDOW)
        if (index < 0) return null

        val flags = pkgInfo.requestedPermissionsFlags
        var isGranted = flags != null &&
            index < flags.size &&
            (flags[index] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0

        if (appOps != null) {
            try {
                val mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    appInfo.uid,
                    pkgInfo.packageName
                )
                if (mode == AppOpsManager.MODE_ALLOWED) {
                    isGranted = true
                }
            } catch (_: SecurityException) {
                // Non-system callers cannot inspect AppOps for other UIDs on some Android builds;
                // fall back to requestedPermissionsFlags.
            }
        }

        return if (isGranted) {
            "Overlay (GRANTED)" to true
        } else {
            "Overlay (Requested)" to false
        }
    }

    private fun queryAccessibilityPackages(pm: PackageManager): Set<String> {
        val intent = Intent("android.accessibilityservice.AccessibilityService")
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, flags)
        }
        return services.mapNotNull { it.serviceInfo?.packageName }.toSet()
    }

    private fun getEnabledAccessibilityPackages(context: Context): Set<String> {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return emptySet()

        val packages = HashSet<String>()
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            val component = ComponentName.unflattenFromString(splitter.next())
            if (component != null) {
                packages.add(component.packageName)
            }
        }
        return packages
    }

    private fun queryDeviceAdminPackages(pm: PackageManager): Set<String> {
        val intent = Intent("android.app.action.DEVICE_ADMIN_ENABLED")
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS
        val receivers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryBroadcastReceivers(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryBroadcastReceivers(intent, flags)
        }
        return receivers.mapNotNull { it.activityInfo?.packageName }.toSet()
    }

    private fun getActiveDeviceAdminPackages(context: Context): Set<String> {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return emptySet()
        return dpm.activeAdmins?.map { it.packageName }?.toSet() ?: emptySet()
    }
}
