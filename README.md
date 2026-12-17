# AppGuard Control

Stealth Anti-Control & App Blocker for Android 10–16 (`minSdk 29`, `targetSdk 35`).

## Build & Install

### Option A: Cloud Build via GitHub Actions (No local Android Studio required)
1. Push `C:\Users\hp\.gemini\antigravity\scratch\AppGuardControl` to a GitHub repository (`main` or `master` branch).
2. Open the **Actions** tab in GitHub — the included workflow `.github/workflows/build-apk.yml` will run automatically (or click **Run workflow** manually).
3. When the job finishes, download **AppGuardControl-debug-apk** (`app-debug.apk`) from the workflow run's **Artifacts** section.

### Option B: Local Build via Android Studio / Gradle
1. Open `C:\Users\hp\.gemini\antigravity\scratch\AppGuardControl` in **Android Studio** (allow Gradle sync to download dependencies and generate the Gradle wrapper if needed), or build from CLI if Gradle is installed:
   ```bash
   gradle assembleDebug
   ```
2. Connect your Android 10–16 device with **USB Debugging** enabled and install the APK:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## Launch (Stealth Entry)

AppGuard Control has **no Home Screen launcher icon**. To open it:
1. Open **Phone Settings → Apps → See all apps → AppGuard Control**.
2. Scroll down and tap **Additional settings in the app** (or **Configure** / **In-app notification/settings** depending on OEM; Android resolves `ACTION_APPLICATION_PREFERENCES`).
   - Quick ADB test shortcut:
     ```bash
     adb shell am start -a android.intent.action.APPLICATION_PREFERENCES -p com.example.appguard
     ```
3. Enter the default 4-digit PIN **`1234`** (change it immediately inside the **Settings** tab).

## Grant Required Permissions

- **Foreground Blocker (`AccessibilityService`)**:
  In **Settings tab → Open Accessibility Settings**, locate **AppGuard Control Blocker** and toggle it **ON**.
  *(On Android 13–16 sideloaded APKs, if the toggle is greyed out as "Restricted setting", open **Settings → Apps → AppGuard Control → ⋮ (top-right menu) → Allow restricted settings** first, then re-open Accessibility.)*
- **Background Internet Kill-Switch (`LocalFirewallVpnService`)**:
  In **Settings tab**, toggle **Background Internet Kill-Switch (Local VPN)** **ON** and accept the system VPN connection prompt.

## Optional: Device Owner Hard-Freeze via ADB

To unlock OS-level `setPackagesSuspended()` + `setApplicationHidden()` **Hard Freeze** toggles:
1. Temporarily remove all accounts (Google/work accounts) from **Settings → Passwords & accounts** (required by Android's `dpm set-device-owner`).
2. Run:
   ```bash
   adb shell dpm set-device-owner com.example.appguard/.AppDeviceAdminReceiver
   ```
3. Re-add your accounts. Re-open **AppGuard Control** and the **Hard Freeze** switch will appear on each app card.
