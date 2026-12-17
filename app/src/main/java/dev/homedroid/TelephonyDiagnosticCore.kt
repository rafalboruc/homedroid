package dev.homedroid

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only telephony access diagnostic.
 *
 * Identifier values are inspected locally and immediately discarded.
 * They are never returned, logged, persisted or added to RouterCore.
 */
internal object TelephonyDiagnosticCore {

    private const val AVAILABLE = "AVAILABLE"
    private const val NON_EMPTY = "NON_EMPTY"
    private const val EMPTY = "EMPTY"
    private const val SECURITY_EXCEPTION = "SECURITY_EXCEPTION"
    private const val UNSUPPORTED = "UNSUPPORTED"
    private const val ERROR = "ERROR"

    /**
     * Some identifiers are restricted to privileged/carrier-authorized callers.
     * This diagnostic deliberately probes those APIs and converts denied access
     * into a status; it never exposes the identifier itself. Platform
     * SecurityExceptions are handled by the guarded reads below.
     */
    @SuppressLint("MissingPermission")
    fun snapshot(context: Context): JSONObject {
        val app = context.applicationContext
        val out = JSONObject()
            .put("observedAtEpochMs", System.currentTimeMillis())
            .put("androidApi", Build.VERSION.SDK_INT)

        out.put("permissions", JSONObject()
            .put("READ_PHONE_STATE", permission(app, Manifest.permission.READ_PHONE_STATE))
            .put("READ_BASIC_PHONE_STATE", permission(app, Manifest.permission.READ_BASIC_PHONE_STATE))
            .put("READ_PHONE_NUMBERS", permission(app, Manifest.permission.READ_PHONE_NUMBERS))
        )

        val telephony = runCatching {
            app.getSystemService(TelephonyManager::class.java)
        }.getOrNull()

        if (telephony == null) {
            return out
                .put("telephonyServiceStatus", UNSUPPORTED)
                .put("defaultCarrierPrivileges", ERROR)
                .put("activeSubscriptionsStatus", ERROR)
                .put("activeSubscriptions", JSONArray())
        }

        out.put("telephonyServiceStatus", AVAILABLE)
            .put("defaultCarrierPrivileges", carrierPrivileges {
                telephony.hasCarrierPrivileges()
            })

        val subscriptions = try {
            app.getSystemService(SubscriptionManager::class.java)
                ?.activeSubscriptionInfoList
        } catch (_: SecurityException) {
            return out
                .put("activeSubscriptionsStatus", SECURITY_EXCEPTION)
                .put("activeSubscriptions", JSONArray())
        } catch (_: Exception) {
            return out
                .put("activeSubscriptionsStatus", ERROR)
                .put("activeSubscriptions", JSONArray())
        }

        if (subscriptions == null) {
            return out
                .put("activeSubscriptionsStatus", ERROR)
                .put("activeSubscriptions", JSONArray())
        }

        val items = JSONArray()

        subscriptions.forEach { info ->
            var scopedTelephonyFailure: String? = null

            val scopedTelephony = try {
                telephony.createForSubscriptionId(info.subscriptionId)
            } catch (_: SecurityException) {
                scopedTelephonyFailure = SECURITY_EXCEPTION
                null
            } catch (_: UnsupportedOperationException) {
                scopedTelephonyFailure = UNSUPPORTED
                null
            } catch (_: Exception) {
                scopedTelephonyFailure = ERROR
                null
            }

            val scopedTelephonyStatus = scopedTelephonyFailure ?: ERROR

            val item = JSONObject()
                .put("slotIndex", info.simSlotIndex.takeIf { it >= 0 } ?: JSONObject.NULL)
                .put("carrierPrivileges", if (scopedTelephony == null) scopedTelephonyStatus else {
                    carrierPrivileges { scopedTelephony.hasCarrierPrivileges() }
                })

            item.put("imei", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (scopedTelephony == null) scopedTelephonyStatus else identifierStatus {
                    scopedTelephony.imei
                }
            } else UNSUPPORTED)

            item.put("imsi", if (scopedTelephony == null) scopedTelephonyStatus else identifierStatus {
                scopedTelephony.subscriberId
            })

            item.put("iccid", identifierStatus {
                info.iccId
            })

            item.put("phoneNumber", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                identifierStatus {
                    app.getSystemService(SubscriptionManager::class.java)
                        ?.getPhoneNumber(info.subscriptionId)
                }
            } else UNSUPPORTED)

            items.put(item)
        }

        return out
            .put("activeSubscriptionsStatus", AVAILABLE)
            .put("activeSubscriptionCount", subscriptions.size)
            .put("activeSubscriptions", items)
    }

    private fun permission(context: Context, name: String): Boolean =
        context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    private inline fun identifierStatus(read: () -> String?): String =
        try {
            if (read().isNullOrBlank()) EMPTY else NON_EMPTY
        } catch (_: SecurityException) {
            SECURITY_EXCEPTION
        } catch (_: UnsupportedOperationException) {
            UNSUPPORTED
        } catch (_: Exception) {
            ERROR
        }

    private inline fun carrierPrivileges(read: () -> Boolean): String =
        try {
            if (read()) "GRANTED" else "NOT_GRANTED"
        } catch (_: SecurityException) {
            SECURITY_EXCEPTION
        } catch (_: UnsupportedOperationException) {
            UNSUPPORTED
        } catch (_: Exception) {
            ERROR
        }
}