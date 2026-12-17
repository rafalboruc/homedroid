package dev.homedroid

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Android 17 local-network protection policy.
 *
 * The permission is intentionally not declared/requested while this app targets API 36:
 * Android's migration guide explicitly says targetSdk <= 36 apps must not add or request it.
 * The check becomes effective only when both the device and app target API 37+.
 */
object LocalNetworkAccess {
    const val ANDROID_17_API = 37
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    fun snapshot(context: Context, now: Long = System.currentTimeMillis()): RouterCore.LocalNetworkAccess {
        val app = context.applicationContext
        val platformApi = Build.VERSION.SDK_INT
        val targetSdk = app.applicationInfo.targetSdkVersion
        val required = requiresLocalNetworkPermission(platformApi, targetSdk)
        val granted = if (required) {
            app.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        } else {
            null
        }
        val state = localNetworkAccessState(platformApi, targetSdk, granted == true)

        return RouterCore.LocalNetworkAccess(
            state = state,
            platformApi = platformApi,
            targetSdk = targetSdk,
            permissionRequired = required,
            permissionGranted = granted,
            observedAtEpochMs = now,
        )
    }

    /** Fails before a broad LAN scan starts; internet-only operations remain unaffected. */
    fun requireAllowed(context: Context) {
        val access = snapshot(context)
        check(access.accessAllowed) {
            "Local network access is blocked. Grant Android permission ACCESS_LOCAL_NETWORK in app settings, then retry discovery."
        }
    }
}

internal fun requiresLocalNetworkPermission(platformApi: Int, targetSdk: Int): Boolean =
    platformApi >= LocalNetworkAccess.ANDROID_17_API &&
        targetSdk >= LocalNetworkAccess.ANDROID_17_API

internal fun localNetworkAccessState(
    platformApi: Int,
    targetSdk: Int,
    permissionGranted: Boolean,
): RouterCore.LocalNetworkAccessState = when {
    !requiresLocalNetworkPermission(platformApi, targetSdk) ->
        RouterCore.LocalNetworkAccessState.NOT_REQUIRED
    permissionGranted -> RouterCore.LocalNetworkAccessState.GRANTED
    else -> RouterCore.LocalNetworkAccessState.DENIED
}
