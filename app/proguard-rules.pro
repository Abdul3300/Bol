# Keep DeviceAdminReceiver, AccessibilityService, and VpnService classes intact
-keep public class * extends android.app.admin.DeviceAdminReceiver
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.net.VpnService
