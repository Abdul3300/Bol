package com.example.appguard

import android.graphics.drawable.Drawable

enum class TabMode {
    APPS,
    AUDITOR,
    SETTINGS
}

data class AppEntry(
    val appName: String,
    val packageName: String,
    val icon: Drawable,
    val isSystemApp: Boolean,
    val isBlocked: Boolean,
    val isHardFrozen: Boolean,
    val riskFlags: List<String>,
    val hasActiveHighRisk: Boolean
)
