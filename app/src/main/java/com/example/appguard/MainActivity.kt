package com.example.appguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.appguard.databinding.ActivityMainBinding
import com.example.appguard.databinding.DialogPinGateBinding
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var appAdapter: AppAdapter

    private var isUnlocked: Boolean = false
    private var currentTab: TabMode = TabMode.APPS
    private var allScannedApps: List<AppEntry> = emptyList()
    private var suppressVpnSwitchListener: Boolean = false

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            LocalFirewallVpnService.start(this)
            Toast.makeText(this, "Local Firewall VPN enabled", Toast.LENGTH_SHORT).show()
        } else {
            AppGuardPrefs.setVpnEnabled(this, false)
            Toast.makeText(this, "VPN permission denied", Toast.LENGTH_SHORT).show()
        }
        refreshEngineStatusUi()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // No-op: notifications are optional feedback; core blocking works either way.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGuardPrefs.ensureDefaultPin(this)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        isUnlocked = savedInstanceState?.getBoolean(KEY_UNLOCKED, false) ?: false

        setupRecyclerView()
        setupTabs()
        setupSearchAndFilters()
        setupSettingsControls()

        if (isUnlocked) {
            unlockDashboard()
        } else {
            binding.rootContent.visibility = View.INVISIBLE
            showPinGateDialog()
        }
    }

    override fun onResume() {
        super.onResume()
        if (isUnlocked) {
            refreshEngineStatusUi()
            loadInstalledApps()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_UNLOCKED, isUnlocked)
    }

    private fun setupRecyclerView() {
        appAdapter = AppAdapter(
            onBlockToggled = { app, isBlocked ->
                AppGuardPrefs.setPackageBlocked(this, app.packageName, isBlocked)
                LocalFirewallVpnService.refreshIfRunning(this)
                allScannedApps = allScannedApps.map { entry ->
                    if (entry.packageName == app.packageName) {
                        entry.copy(isBlocked = isBlocked)
                    } else {
                        entry
                    }
                }
                applyFiltersAndSubmit()
            },
            onHardFreezeToggled = { app, freeze ->
                val result = DeviceOwnerHelper.setHardFreeze(this, app.packageName, freeze)
                result.onSuccess { frozen ->
                    val status = if (frozen) "Hard-frozen" else "Unfrozen"
                    Toast.makeText(this, "$status: ${app.appName}", Toast.LENGTH_SHORT).show()
                    allScannedApps = allScannedApps.map { entry ->
                        if (entry.packageName == app.packageName) {
                            entry.copy(isHardFrozen = frozen)
                        } else {
                            entry
                        }
                    }
                    applyFiltersAndSubmit()
                }.onFailure { err ->
                    Toast.makeText(
                        this,
                        err.message ?: "Failed to update freeze state",
                        Toast.LENGTH_LONG
                    ).show()
                    applyFiltersAndSubmit()
                }
            },
            onOpenAppInfo = { app ->
                openAppDetailsSettings(app.packageName)
            }
        )

        binding.rvApps.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = appAdapter
            itemAnimator = null
        }
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentTab = when (tab?.position) {
                    1 -> TabMode.AUDITOR
                    2 -> TabMode.SETTINGS
                    else -> TabMode.APPS
                }
                updateTabVisibility()
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        })
    }

    private fun setupSearchAndFilters() {
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFiltersAndSubmit()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.cbShowSystem.setOnCheckedChangeListener { _, _ ->
            applyFiltersAndSubmit()
        }
    }

    private fun setupSettingsControls() {
        binding.btnConfigureAccessibility.setOnClickListener {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
        }

        binding.switchVpnFirewall.setOnCheckedChangeListener { _, isChecked ->
            if (suppressVpnSwitchListener) return@setOnCheckedChangeListener
            if (isChecked) {
                val prepareIntent = VpnService.prepare(this)
                if (prepareIntent != null) {
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    LocalFirewallVpnService.start(this)
                    Toast.makeText(this, "Local Firewall VPN enabled", Toast.LENGTH_SHORT).show()
                }
            } else {
                LocalFirewallVpnService.stop(this)
                Toast.makeText(this, "Local Firewall VPN disabled", Toast.LENGTH_SHORT).show()
            }
            refreshEngineStatusUi()
        }

        binding.btnUpdatePin.setOnClickListener {
            handlePinChange()
        }

        binding.btnLockNow.setOnClickListener {
            isUnlocked = false
            binding.rootContent.visibility = View.INVISIBLE
            showPinGateDialog()
        }

        binding.btnClearBlocked.setOnClickListener {
            AppGuardPrefs.clearBlockedPackages(this)
            LocalFirewallVpnService.refreshIfRunning(this)
            allScannedApps = allScannedApps.map { it.copy(isBlocked = false) }
            applyFiltersAndSubmit()
            Toast.makeText(this, "Cleared all blocked apps", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPinGateDialog() {
        val pinBinding = DialogPinGateBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(pinBinding.root)
            .setCancelable(false)
            .setPositiveButton(R.string.pin_unlock, null)
            .setNegativeButton(R.string.pin_exit) { _, _ ->
                finishAndRemoveTask()
            }
            .create()

        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            val unlockBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val attemptUnlock = {
                val entered = pinBinding.etPinInput.text?.toString()?.trim().orEmpty()
                if (entered.length == 4 && AppGuardPrefs.verifyPin(this, entered)) {
                    dialog.dismiss()
                    unlockDashboard()
                } else {
                    pinBinding.tvPinError.isVisible = true
                    pinBinding.etPinInput.text?.clear()
                }
            }

            unlockBtn.setOnClickListener { attemptUnlock() }
            pinBinding.etPinInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    attemptUnlock()
                    true
                } else {
                    false
                }
            }
        }
        dialog.show()
    }

    private fun unlockDashboard() {
        isUnlocked = true
        binding.rootContent.visibility = View.VISIBLE
        requestNotificationsIfNeeded()
        updateTabVisibility()
        refreshEngineStatusUi()
        loadInstalledApps()
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun updateTabVisibility() {
        val showSettings = currentTab == TabMode.SETTINGS
        binding.appsPageContainer.isVisible = !showSettings
        binding.settingsPageContainer.isVisible = showSettings
        if (!showSettings) {
            applyFiltersAndSubmit()
        }
    }

    private fun loadInstalledApps() {
        binding.progressLoading.isVisible = allScannedApps.isEmpty()
        lifecycleScope.launch {
            val scanned = withContext(Dispatchers.IO) {
                AppScanner.scanInstalledApps(this@MainActivity)
            }
            allScannedApps = scanned
            binding.progressLoading.isVisible = false
            appAdapter.isDeviceOwnerMode = DeviceOwnerHelper.isDeviceOwner(this@MainActivity)
            applyFiltersAndSubmit()
        }
    }

    private fun applyFiltersAndSubmit() {
        if (currentTab == TabMode.SETTINGS) return

        val query = binding.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val includeSystem = binding.cbShowSystem.isChecked

        val filtered = when (currentTab) {
            TabMode.APPS -> {
                allScannedApps.filter { app ->
                    (includeSystem || !app.isSystemApp || app.isBlocked || app.isHardFrozen) &&
                        (query.isEmpty() ||
                            app.appName.lowercase().contains(query) ||
                            app.packageName.lowercase().contains(query))
                }
            }
            TabMode.AUDITOR -> {
                allScannedApps
                    .filter { app ->
                        app.riskFlags.isNotEmpty() &&
                            (includeSystem || !app.isSystemApp || app.hasActiveHighRisk || app.isBlocked) &&
                            (query.isEmpty() ||
                                app.appName.lowercase().contains(query) ||
                                app.packageName.lowercase().contains(query))
                    }
                    .sortedWith(
                        compareByDescending<AppEntry> { it.hasActiveHighRisk }
                            .thenByDescending { it.isBlocked }
                            .thenByDescending { it.riskFlags.size }
                            .thenBy { it.appName.lowercase() }
                    )
            }
            TabMode.SETTINGS -> emptyList()
        }

        appAdapter.submitList(filtered)
        binding.tvAppCount.text = "${filtered.size} apps"
        binding.tvEmptyState.isVisible = filtered.isEmpty() && !binding.progressLoading.isVisible
    }

    private fun refreshEngineStatusUi() {
        val accessibilityActive = AppMonitorService.isServiceEnabled(this)
        val vpnActive = AppGuardPrefs.isVpnEnabled(this) && VpnService.prepare(this) == null
        val isDeviceOwner = DeviceOwnerHelper.isDeviceOwner(this)

        appAdapter.isDeviceOwnerMode = isDeviceOwner

        binding.tvHeaderBlockerStatus.text =
            if (accessibilityActive) "Blocker: ON" else "Blocker: OFF"
        binding.tvHeaderBlockerStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (accessibilityActive) R.color.status_active else R.color.status_risk
            )
        )

        binding.tvHeaderVpnStatus.text =
            if (vpnActive) "Firewall VPN: ON" else "Firewall VPN: OFF"
        binding.tvHeaderVpnStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (vpnActive) R.color.status_active else R.color.text_secondary
            )
        )

        binding.tvHeaderDeviceOwnerStatus.text =
            if (isDeviceOwner) "DO: Active" else "DO: Standard"
        binding.tvHeaderDeviceOwnerStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (isDeviceOwner) R.color.status_warn else R.color.text_secondary
            )
        )

        binding.tvAccessibilityStatus.text = if (accessibilityActive) {
            "Foreground Blocker (Accessibility): ACTIVE"
        } else {
            "Foreground Blocker (Accessibility): DISABLED — Tap below to enable"
        }
        binding.tvAccessibilityStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (accessibilityActive) R.color.status_active else R.color.status_risk
            )
        )

        suppressVpnSwitchListener = true
        binding.switchVpnFirewall.isChecked = vpnActive
        suppressVpnSwitchListener = false

        val blockedCount = AppGuardPrefs.getBlockedPackages(this).size
        binding.tvVpnStatus.text = if (vpnActive) {
            "Running locally ($blockedCount blocked app(s) sinkholed)"
        } else {
            "Drops all traffic for blocked apps locally"
        }

        binding.tvDeviceOwnerStatus.text = if (isDeviceOwner) {
            "Device Owner Hard-Freeze: ACTIVE (Hard Freeze toggles enabled)"
        } else {
            "Device Owner Hard-Freeze: Inactive"
        }
        binding.tvDeviceOwnerStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (isDeviceOwner) R.color.status_active else R.color.text_primary
            )
        )
        binding.tvDeviceOwnerHint.isVisible = !isDeviceOwner
    }

    private fun handlePinChange() {
        val current = binding.etCurrentPin.text?.toString()?.trim().orEmpty()
        val next = binding.etNewPin.text?.toString()?.trim().orEmpty()
        val confirm = binding.etConfirmPin.text?.toString()?.trim().orEmpty()

        if (!AppGuardPrefs.verifyPin(this, current)) {
            Toast.makeText(this, "Current PIN is incorrect", Toast.LENGTH_SHORT).show()
            return
        }
        if (next.length != 4 || !next.all { it.isDigit() }) {
            Toast.makeText(this, "New PIN must be exactly 4 digits", Toast.LENGTH_SHORT).show()
            return
        }
        if (next != confirm) {
            Toast.makeText(this, "New PIN confirmation does not match", Toast.LENGTH_SHORT).show()
            return
        }

        AppGuardPrefs.savePin(this, next)
        binding.etCurrentPin.text?.clear()
        binding.etNewPin.text?.clear()
        binding.etConfirmPin.text?.clear()
        Toast.makeText(this, "Security PIN updated", Toast.LENGTH_SHORT).show()
    }

    private fun openAppDetailsSettings(packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    companion object {
        private const val KEY_UNLOCKED = "state_is_unlocked"
    }
}
