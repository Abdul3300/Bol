package com.example.appguard

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager

object DeviceOwnerHelper {

    private val PROTECTED_SYSTEM_PACKAGES = setOf(
        "android",
        "com.android.settings",
        "com.android.systemui"
    )

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return try {
            dpm.isDeviceOwnerApp(context.packageName)
        } catch (_: SecurityException) {
            false
        }
    }

    fun isPackageFrozen(context: Context, packageName: String): Boolean {
        if (!isDeviceOwner(context)) return false
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        val admin = AppDeviceAdminReceiver.componentName(context)
        return try {
            val suspended = dpm.isPackageSuspended(admin, packageName)
            val hidden = dpm.isApplicationHidden(admin, packageName)
            suspended || hidden
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun setHardFreeze(context: Context, packageName: String, freeze: Boolean): Result<Boolean> {
        if (!isDeviceOwner(context)) {
            return Result.failure(IllegalStateException("AppGuard Control is not Device Owner."))
        }
        if (packageName == context.packageName || packageName in PROTECTED_SYSTEM_PACKAGES) {
            return Result.failure(
                IllegalArgumentException("Cannot freeze protected package: $packageName")
            )
        }

        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable."))
        val admin = AppDeviceAdminReceiver.componentName(context)

        return try {
            if (freeze) {
                val failedPackages = dpm.setPackagesSuspended(admin, arrayOf(packageName), true)
                val hiddenApplied = dpm.setApplicationHidden(admin, packageName, true)
                if (failedPackages.isNotEmpty() && !hiddenApplied) {
                    Result.failure(
                        IllegalStateException("OS refused to suspend or hide $packageName.")
                    )
                } else {
                    Result.success(true)
                }
            } else {
                dpm.setApplicationHidden(admin, packageName, false)
                dpm.setPackagesSuspended(admin, arrayOf(packageName), false)
                Result.success(false)
            }
        } catch (e: SecurityException) {
            Result.failure(e)
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }
}
