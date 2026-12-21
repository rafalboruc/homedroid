package dev.homedroid

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Read-only assessment; this class never executes network operations. */
internal object RouterControlCore {
    fun availability(context: Context): JSONObject {
        val app = context.applicationContext
        val packageName = app.packageName
        val now = System.currentTimeMillis()
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        val deviceOwner = runCatching { dpm?.isDeviceOwnerApp(packageName) == true }.getOrDefault(false)
        val profileOwner = runCatching { dpm?.isProfileOwnerApp(packageName) == true }.getOrDefault(false)
        val systemApp = runCatching {
            val flags = app.packageManager.getApplicationInfo(packageName, 0).flags
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)
        val privileged = app.checkSelfPermission("android.permission.TETHER_PRIVILEGED") == android.content.pm.PackageManager.PERMISSION_GRANTED
        val writeSettings = runCatching { Settings.System.canWrite(app) }.getOrDefault(false)
        // Device/profile ownership and system installation are deliberately not conflated.
        // Android's public Wi-Fi toggle exception is treated as verified only for device-owner
        // and system-app deployments; profile-owner status alone is not sufficient here.
        val ownerWifi = deviceOwner || systemApp
        // TetheringManager inventory/callback APIs exist from Android 11 (API 30).
        // Public startTethering/stopTethering control APIs are available from Android 16 (API 36).
        val tetheringInventoryApiAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val tetheringControlApiAvailable = Build.VERSION.SDK_INT >= 36
        val tetherAllowed = privileged || writeSettings
        fun item(id: String, title: String, status: String, execution: String, permission: String? = null, action: String? = null, reason: String? = null) = JSONObject()
            .put("id", id).put("title", title).put("status", status).put("execution", execution)
            .put("permission", permission ?: JSONObject.NULL).put("settingsAction", action ?: JSONObject.NULL)
            .put("reason", reason ?: JSONObject.NULL).put("observedAtEpochMs", now)
        val operations = JSONArray()
        listOf("wifi.sta.enable" to "Enable Wi-Fi client", "wifi.sta.disable" to "Disable Wi-Fi client").forEach { (id, title) ->
            operations.put(if (ownerWifi) item(id, title, "SUPPORTED", "WIFI_MANAGER", reason = "Owner/system execution path detected; runtime state must still be verified.")
            else item(id, title, "USER_ACTION_REQUIRED", "OPEN_SYSTEM_SETTINGS", action = Settings.ACTION_WIFI_SETTINGS, reason = "Android 10+ blocks direct Wi-Fi enable/disable for ordinary apps."))
        }
        listOf("wifi.ap.enable" to "Enable Wi-Fi hotspot", "wifi.ap.disable" to "Disable Wi-Fi hotspot").forEach { (id, title) ->
            operations.put(when {
                !tetheringControlApiAvailable -> item(id, title, "UNAVAILABLE", "NONE", reason = "Public TetheringManager start/stop control requires Android 16 (API 36) or newer.")
                tetherAllowed -> item(id, title, "SUPPORTED", "TETHERING_MANAGER", permission = if (privileged) "TETHER_PRIVILEGED" else "WRITE_SETTINGS", reason = "Permission path present; verify callback and resulting interface state.")
                else -> item(id, title, "REQUIRES_PERMISSION", "REQUEST_WRITE_SETTINGS", permission = "WRITE_SETTINGS", action = Settings.ACTION_MANAGE_WRITE_SETTINGS, reason = "Tethering requires TETHER_PRIVILEGED or special WRITE_SETTINGS access." )
            })
        }
        val noRootCapabilities = JSONArray().also { out ->
            RouterNoRootPolicy.evaluate(
                androidApi = Build.VERSION.SDK_INT,
                writeSettingsGranted = writeSettings,
                tetherPrivilegedGranted = privileged,
                ownerOrSystemWifiControl = ownerWifi,
            ).forEach { capability ->
                out.put(JSONObject()
                    .put("id", capability.id)
                    .put("status", capability.status)
                    .put("accessLevel", capability.accessLevel)
                    .put("adapterId", capability.adapterId)
                    .put("reason", capability.reason)
                    .put("observedAtEpochMs", now))
            }
        }
        return JSONObject().put("apiVersion", 1).put("readOnly", true).put("operations", operations)
            .put("noRootCapabilities", noRootCapabilities)
            .put("appContext", JSONObject().put("packageName", packageName).put("androidApi", Build.VERSION.SDK_INT)
                .put("targetSdk", app.applicationInfo.targetSdkVersion).put("deviceOwner", deviceOwner)
                .put("profileOwner", profileOwner).put("systemApp", systemApp)
                .put("writeSettingsGranted", writeSettings).put("tetherPrivilegedGranted", privileged)
                .put("tetheringInventoryApiAvailable", tetheringInventoryApiAvailable)
                .put("tetheringControlApiAvailable", tetheringControlApiAvailable)
                // Kept temporarily for clients built against the first read-only schema.
                .put("tetheringApiAvailable", tetheringInventoryApiAvailable))
            .put("warning", "Read-only availability assessment. No Wi-Fi or tethering operation is executed.")
    }
}
