package com.prism.music.ui.screens.everwave

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prism.music.R
import com.prism.music.data.everwave.BackgroundReliabilityHelper
import com.prism.music.data.everwave.BackgroundSetupStatus
import com.prism.music.data.everwave.DeviceFamily
import com.prism.music.data.everwave.DeviceGuidanceInfo
import com.prism.music.data.everwave.StepVerificationState
import com.prism.music.data.everwave.SystemReliabilityStatus
import com.prism.music.tr
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.screens.settings.SettingsPageScaffold

@Composable
fun BackgroundReliabilityScreen(
    bottomPadding: Dp,
    status: BackgroundSetupStatus,
    savedDeviceKey: String,
    startInIntro: Boolean,
    onUpdateStatus: (BackgroundSetupStatus, String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val device = remember { BackgroundReliabilityHelper.detectDevice() }
    var systemStatus by remember { mutableStateOf(BackgroundReliabilityHelper.inspectSystemStatus(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                systemStatus = BackgroundReliabilityHelper.inspectSystemStatus(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackgroundReliabilityContent(
        bottomPadding = bottomPadding,
        device = device,
        systemStatus = systemStatus,
        setupStatus = status,
        savedDeviceKey = savedDeviceKey,
        startInIntro = startInIntro,
        onOpenBatterySettings = { BackgroundReliabilityHelper.openBatterySettings(context) },
        onOpenManufacturerSettings = {
            BackgroundReliabilityHelper.openManufacturerBackgroundSettings(context, device.family)
        },
        onOpenBackgroundDataSettings = { BackgroundReliabilityHelper.openBackgroundDataSettings(context) },
        onUpdateStatus = { newStatus -> onUpdateStatus(newStatus, device.deviceKey) },
        onClose = onClose,
    )
}

@Composable
internal fun BackgroundReliabilityContent(
    bottomPadding: Dp,
    device: DeviceGuidanceInfo,
    systemStatus: SystemReliabilityStatus,
    setupStatus: BackgroundSetupStatus,
    savedDeviceKey: String,
    startInIntro: Boolean,
    onOpenBatterySettings: () -> Boolean,
    onOpenManufacturerSettings: () -> Boolean,
    onOpenBackgroundDataSettings: () -> Boolean,
    onUpdateStatus: (BackgroundSetupStatus) -> Unit,
    onClose: () -> Unit,
) {
    var showSteps by remember(startInIntro) { mutableStateOf(!startInIntro) }
    var intentMessage by remember { mutableStateOf<String?>(null) }
    val deviceChanged = savedDeviceKey.isNotEmpty() && savedDeviceKey != device.deviceKey

    val batteryState = if (systemStatus.isIgnoringBatteryOptimizations == true) {
        StepVerificationState.VERIFIED_COMPLETE
    } else {
        StepVerificationState.NEEDS_ACTION
    }
    val dataState = if (systemStatus.isBackgroundDataUnrestricted == true) {
        StepVerificationState.VERIFIED_COMPLETE
    } else {
        StepVerificationState.NEEDS_ACTION
    }
    val oemState = if (setupStatus == BackgroundSetupStatus.COMPLETED && !deviceChanged) {
        StepVerificationState.MANUAL_CONFIRMED
    } else {
        StepVerificationState.MANUAL_PENDING
    }
    val verifiedCount = listOf(batteryState, dataState).count { it == StepVerificationState.VERIFIED_COMPLETE }

    SettingsPageScaffold(
        title = tr(R.string.everwave_bg_reliability_title),
        bottomPadding = bottomPadding,
        showBack = true,
        onBack = onClose,
    ) {
        if (!showSteps) {
            item("intro") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .testTag("everwave:bg_intro"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        tr(R.string.everwave_bg_intro_title),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        tr(R.string.everwave_bg_intro_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        tr(R.string.everwave_bg_intro_optional),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrismButton(
                            onClick = {
                                onUpdateStatus(BackgroundSetupStatus.IN_PROGRESS)
                                showSteps = true
                            },
                        ) {
                            Text(tr(R.string.everwave_bg_setup_now))
                        }
                        PrismOutlinedButton(
                            onClick = {
                                onUpdateStatus(BackgroundSetupStatus.SKIPPED)
                                onClose()
                            },
                        ) {
                            Text(tr(R.string.everwave_bg_skip))
                        }
                    }
                }
            }
            return@SettingsPageScaffold
        }

        if (intentMessage != null) {
            item("intent_msg") {
                Text(
                    intentMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        item("status_summary") {
            val statusLabel = when {
                deviceChanged && setupStatus == BackgroundSetupStatus.COMPLETED ->
                    tr(R.string.everwave_bg_reliability_status_review)
                setupStatus == BackgroundSetupStatus.COMPLETED &&
                    (batteryState == StepVerificationState.NEEDS_ACTION || dataState == StepVerificationState.NEEDS_ACTION) ->
                    "Action needed · A verified setting is disabled ($verifiedCount/2 verified)"
                setupStatus == BackgroundSetupStatus.COMPLETED ->
                    "${tr(R.string.everwave_bg_reliability_status_completed)} ($verifiedCount/2 verified + manual check confirmed)"
                setupStatus == BackgroundSetupStatus.SKIPPED ->
                    "${tr(R.string.everwave_bg_reliability_status_skipped)} ($verifiedCount/2 verified)"
                verifiedCount == 2 ->
                    "2/2 verified · Confirm manufacturer step below"
                setupStatus == BackgroundSetupStatus.IN_PROGRESS || verifiedCount > 0 ->
                    "${tr(R.string.everwave_bg_reliability_status_in_progress)} ($verifiedCount/2 verified)"
                else -> tr(R.string.everwave_bg_reliability_status_not_started)
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Status: $statusLabel",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("everwave:bg_status_summary"),
                )
                if (device.manufacturer.isNotEmpty() || device.model.isNotEmpty()) {
                    Text(
                        "Device: ${listOf(device.manufacturer, device.model).filter { it.isNotBlank() }.joinToString(" ")} (Android ${device.sdkInt})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item("step_a_battery") {
            val batteryStatusText = when {
                batteryState == StepVerificationState.VERIFIED_COMPLETE ->
                    "Completed (Verified) · Battery optimization is already unrestricted."
                systemStatus.isIgnoringBatteryOptimizations == false ->
                    "Needs attention · Battery optimization active (may restrict background socket)"
                else -> "Needs attention · Check in Android settings"
            }
            StepCard(
                title = "Step 1 · Battery restrictions",
                statusText = batteryStatusText,
                body = "Allowing unrestricted battery usage helps Everwave keep its connection active while playing in the background.",
                actionLabel = if (batteryState == StepVerificationState.VERIFIED_COMPLETE) null else "Open battery settings",
                modifier = Modifier.testTag("everwave:bg_step_battery"),
                onAction = {
                    onUpdateStatus(BackgroundSetupStatus.IN_PROGRESS)
                    intentMessage = if (onOpenBatterySettings()) null else tr(R.string.everwave_bg_intent_unavailable)
                },
            )
        }

        item("step_b_oem") {
            val (oemTitle, oemBody, oemTag) = when (device.family) {
                DeviceFamily.XIAOMI_FAMILY -> Triple(
                    "Step 2 · Xiaomi / Redmi / POCO background settings",
                    "1. Enable Background autostart for Everwave where available.\n2. Set Battery saver to No restrictions (or equivalent).\nExact menu names vary by HyperOS / MIUI version.",
                    "everwave:bg_oem_xiaomi",
                )
                DeviceFamily.SAMSUNG -> Triple(
                    "Step 2 · Samsung background settings",
                    "1. Remove Everwave from Sleeping apps and Deep sleeping apps.\n2. Add Everwave to Never sleeping apps if available.\n3. Set Battery usage to Unrestricted.",
                    "everwave:bg_oem_samsung",
                )
                DeviceFamily.GENERIC_ANDROID -> Triple(
                    "Step 2 · Background app activity",
                    "In App info → Battery (or App battery usage), allow background activity so Android does not suspend Everwave during playback.",
                    "everwave:bg_oem_generic",
                )
            }
            val oemStatusText = if (oemState == StepVerificationState.MANUAL_CONFIRMED) {
                "Confirmed by you · Reopen settings anytime if your device behavior changes."
            } else {
                "Manual check needed · Manufacturer settings cannot be verified automatically."
            }
            StepCard(
                title = oemTitle,
                statusText = oemStatusText,
                body = oemBody,
                actionLabel = "Open background settings",
                modifier = Modifier.testTag(oemTag),
                onAction = {
                    onUpdateStatus(BackgroundSetupStatus.IN_PROGRESS)
                    intentMessage = if (onOpenManufacturerSettings()) null else tr(R.string.everwave_bg_intent_unavailable)
                },
            )
        }

        item("step_c_data") {
            val dataStatusText = when {
                dataState == StepVerificationState.VERIFIED_COMPLETE ->
                    "Completed (Verified) · Background data is already allowed."
                systemStatus.isBackgroundDataRestricted == true ->
                    "Needs attention · Background data restricted"
                else -> "Needs attention · Check in App info → Mobile data & Wi-Fi"
            }
            StepCard(
                title = "Step 3 · Background data",
                statusText = dataStatusText,
                body = "Background data must be allowed so Everwave can communicate with Supabase while the app is not visible.",
                actionLabel = if (dataState == StepVerificationState.VERIFIED_COMPLETE) null else "Open data usage settings",
                modifier = Modifier.testTag("everwave:bg_step_data"),
                onAction = {
                    onUpdateStatus(BackgroundSetupStatus.IN_PROGRESS)
                    intentMessage = if (onOpenBackgroundDataSettings()) null else tr(R.string.everwave_bg_intent_unavailable)
                },
            )
        }

        item("safeguard_and_finish") {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Note: These settings reduce background interruptions, but network drops, Android Doze, process termination, or OEM policies can still interrupt a connection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrismButton(
                        onClick = {
                            onUpdateStatus(BackgroundSetupStatus.COMPLETED)
                            onClose()
                        },
                    ) {
                        Text(tr(R.string.everwave_bg_mark_complete))
                    }
                    PrismTextButton(
                        onClick = {
                            if (setupStatus != BackgroundSetupStatus.COMPLETED) {
                                onUpdateStatus(BackgroundSetupStatus.SKIPPED)
                            }
                            onClose()
                        },
                    ) {
                        Text(if (setupStatus == BackgroundSetupStatus.COMPLETED) "Done" else tr(R.string.everwave_bg_skip))
                    }
                }
            }
        }
    }
}

@Composable
private fun StepCard(
    title: String,
    statusText: String,
    body: String,
    actionLabel: String?,
    modifier: Modifier = Modifier,
    onAction: () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                statusText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null) {
                PrismOutlinedButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}
