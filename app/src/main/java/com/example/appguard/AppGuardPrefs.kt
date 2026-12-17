package com.example.appguard

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom

object AppGuardPrefs {
    private const val PREFS_NAME = "appguard_control_prefs"
    private const val KEY_BLOCKED_PACKAGES = "blocked_packages"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_PIN_SALT = "pin_salt"
    private const val KEY_VPN_ENABLED = "vpn_enabled"
    private const val DEFAULT_PIN = "1234"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getBlockedPackages(context: Context): Set<String> {
        val raw = prefs(context).getStringSet(KEY_BLOCKED_PACKAGES, emptySet()) ?: emptySet()
        return HashSet(raw)
    }

    fun isPackageBlocked(context: Context, packageName: String): Boolean =
        getBlockedPackages(context).contains(packageName)

    fun setPackageBlocked(context: Context, packageName: String, blocked: Boolean) {
        val updated = getBlockedPackages(context).toMutableSet()
        if (blocked) {
            updated.add(packageName)
        } else {
            updated.remove(packageName)
        }
        prefs(context).edit().putStringSet(KEY_BLOCKED_PACKAGES, updated).apply()
    }

    fun clearBlockedPackages(context: Context) {
        prefs(context).edit().putStringSet(KEY_BLOCKED_PACKAGES, emptySet()).apply()
    }

    fun isVpnEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VPN_ENABLED, false)

    fun setVpnEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VPN_ENABLED, enabled).apply()
    }

    fun ensureDefaultPin(context: Context) {
        val p = prefs(context)
        if (!p.contains(KEY_PIN_HASH) || !p.contains(KEY_PIN_SALT)) {
            savePin(context, DEFAULT_PIN)
        }
    }

    fun verifyPin(context: Context, candidatePin: String): Boolean {
        ensureDefaultPin(context)
        val p = prefs(context)
        val salt = p.getString(KEY_PIN_SALT, null) ?: return false
        val expectedHash = p.getString(KEY_PIN_HASH, null) ?: return false
        val actualHash = hashPin(candidatePin, salt)
        return MessageDigest.isEqual(
            actualHash.toByteArray(Charsets.UTF_8),
            expectedHash.toByteArray(Charsets.UTF_8)
        )
    }

    fun savePin(context: Context, newPin: String) {
        require(newPin.length == 4 && newPin.all { it.isDigit() }) {
            "PIN must be exactly 4 digits"
        }
        val saltBytes = ByteArray(16)
        SecureRandom().nextBytes(saltBytes)
        val saltHex = saltBytes.joinToString("") { "%02x".format(it) }
        val hashHex = hashPin(newPin, saltHex)
        prefs(context).edit()
            .putString(KEY_PIN_SALT, saltHex)
            .putString(KEY_PIN_HASH, hashHex)
            .apply()
    }

    private fun hashPin(pin: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("$saltHex:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
