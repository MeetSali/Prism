package com.prism.music.data.everwave

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

enum class BackgroundSetupStatus {
    NOT_STARTED,
    IN_PROGRESS,
    COMPLETED,
    SKIPPED,
}

enum class DeviceFamily {
    XIAOMI_FAMILY,
    SAMSUNG,
    GENERIC_ANDROID,
}

data class DeviceGuidanceInfo(
    val family: DeviceFamily,
    val manufacturer: String,
    val brand: String,
    val model: String,
    val sdkInt: Int,
) {
    val deviceKey: String
        get() = "${manufacturer.trim().lowercase()}|$sdkInt"
}

data class SystemReliabilityStatus(
    val isIgnoringBatteryOptimizations: Boolean?,
    val isBackgroundDataRestricted: Boolean?,
) {
    val isBackgroundDataUnrestricted: Boolean?
        get() = isBackgroundDataRestricted?.let { !it }
}

enum class StepVerificationState {
    VERIFIED_COMPLETE,
    NEEDS_ACTION,
    MANUAL_CONFIRMED,
    MANUAL_PENDING,
}

object BackgroundReliabilityHelper {

    fun detectDevice(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
        model: String = Build.MODEL.orEmpty(),
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): DeviceGuidanceInfo {
        val m = manufacturer.trim().lowercase()
        val b = brand.trim().lowercase()
        val family = when {
            m in XIAOMI_BRANDS || b in XIAOMI_BRANDS -> DeviceFamily.XIAOMI_FAMILY
            m == "samsung" || b == "samsung" -> DeviceFamily.SAMSUNG
            else -> DeviceFamily.GENERIC_ANDROID
        }
        return DeviceGuidanceInfo(
            family = family,
            manufacturer = manufacturer.trim(),
            brand = brand.trim(),
            model = model.trim(),
            sdkInt = sdkInt,
        )
    }

    fun inspectSystemStatus(context: Context): SystemReliabilityStatus {
        val pm = context.getSystemService(PowerManager::class.java)
        val ignoringBattery = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull()

        val cm = context.getSystemService(ConnectivityManager::class.java)
        val bgDataRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                when (cm?.restrictBackgroundStatus) {
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED,
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> false
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> true
                    else -> null
                }
            }.getOrNull()
        } else {
            null
        }

        return SystemReliabilityStatus(
            isIgnoringBatteryOptimizations = ignoringBattery,
            isBackgroundDataRestricted = bgDataRestricted,
        )
    }

    /**
     * Opens the standard Android battery optimization list or app details page.
     * Never uses `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
     */
    fun openBatterySettings(context: Context): Boolean {
        val appDetails = appDetailsIntent(context)
        val batteryList = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        return tryStartFirstResolvable(context, listOf(batteryList, appDetails))
    }

    fun openManufacturerBackgroundSettings(context: Context, family: DeviceFamily): Boolean {
        val appDetails = appDetailsIntent(context)
        val candidates = when (family) {
            DeviceFamily.XIAOMI_FAMILY -> listOf(
                Intent().setComponent(
                    ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity",
                    )
                ),
                appDetails,
            )
            DeviceFamily.SAMSUNG -> listOf(
                appDetails,
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
            DeviceFamily.GENERIC_ANDROID -> listOf(
                appDetails,
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
        }
        return tryStartFirstResolvable(context, candidates)
    }

    fun openBackgroundDataSettings(context: Context): Boolean {
        val appDetails = appDetailsIntent(context)
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                add(
                    Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                )
            }
            add(appDetails)
        }
        return tryStartFirstResolvable(context, candidates)
    }

    internal fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }

    internal fun tryStartFirstResolvable(context: Context, intents: List<Intent>): Boolean {
        val pm = context.packageManager
        for (intent in intents) {
            val prepared = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = runCatching { pm.resolveActivity(prepared, 0) }.getOrNull()
            if (resolved != null) {
                val started = runCatching { context.startActivity(prepared) }.isSuccess
                if (started) return true
            }
        }
        return false
    }

    private val XIAOMI_BRANDS = setOf("xiaomi", "redmi", "poco")
}
