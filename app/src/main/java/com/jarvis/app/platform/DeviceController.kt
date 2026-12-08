package com.jarvis.app.platform

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.SearchManager
import android.app.role.RoleManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.jarvis.app.domain.model.AgendaItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class ActionOutcome(
    val ok: Boolean,
    val summary: String
)

data class ResolvedAppInfo(
    val packageName: String,
    val label: String
)

data class VolumeStateSnapshot(
    val streamVolume: Int,
    val maxVolume: Int,
    val isMuted: Boolean,
    val isFixed: Boolean
)

class DeviceController(private val context: Context) {

    @Volatile
    private var torchEnabled = false

    @Volatile
    private var lastVerifiedTorchState: Boolean? = null

    internal var torchStateVerifierOverride: ((cameraId: String, expectedOn: Boolean) -> Boolean?)? = null
    internal var volumeStateOverride: (() -> VolumeStateSnapshot?)? = null

    fun findFlashlightCameraId(): String? {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
            cm.cameraIdList.firstOrNull { id ->
                runCatching {
                    cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }.getOrDefault(false)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun toggleFlashlight(enable: Boolean? = null): ActionOutcome {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return ActionOutcome(false, "Camera service is unavailable on this device.")
            val cameraId = findFlashlightCameraId()
                ?: return ActionOutcome(false, "No camera flash hardware found on this device.")
            val next = enable ?: !torchEnabled

            val overrideVerifier = torchStateVerifierOverride
            if (overrideVerifier != null) {
                cm.setTorchMode(cameraId, next)
                val observed = overrideVerifier(cameraId, next)
                if (observed != null && observed != next) {
                    return ActionOutcome(
                        false,
                        "Flashlight state could not be verified (expected ${if (next) "on" else "off"}, reported ${if (observed) "on" else "off"})."
                    )
                }
                torchEnabled = next
                lastVerifiedTorchState = observed ?: next
                val suffix = if (observed != null) " (verified)" else ""
                return ActionOutcome(true, if (next) "Flashlight turned on$suffix." else "Flashlight turned off$suffix.")
            }

            // Observe OS TorchCallback where supported on a short-lived HandlerThread
            val thread = android.os.HandlerThread("jarvis-torch-verify").apply { start() }
            val handler = android.os.Handler(thread.looper)
            val initialLatch = java.util.concurrent.CountDownLatch(1)
            val transitionLatch = java.util.concurrent.CountDownLatch(1)
            val sawAnyCallback = java.util.concurrent.atomic.AtomicBoolean(false)
            val torchUnavailable = java.util.concurrent.atomic.AtomicBoolean(false)
            val targetObserved = java.util.concurrent.atomic.AtomicBoolean(false)
            val latestState = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val postSetIssued = java.util.concurrent.atomic.AtomicBoolean(false)

            val callback = object : CameraManager.TorchCallback() {
                override fun onTorchModeUnavailable(camId: String) {
                    if (camId == cameraId) {
                        sawAnyCallback.set(true)
                        torchUnavailable.set(true)
                        initialLatch.countDown()
                        if (postSetIssued.get()) transitionLatch.countDown()
                    }
                }

                override fun onTorchModeChanged(camId: String, enabled: Boolean) {
                    if (camId == cameraId) {
                        sawAnyCallback.set(true)
                        torchUnavailable.set(false)
                        latestState.set(enabled)
                        initialLatch.countDown()
                        if (postSetIssued.get() && enabled == next) {
                            targetObserved.set(true)
                            transitionLatch.countDown()
                        }
                    }
                }
            }

            try {
                cm.registerTorchCallback(callback, handler)
                initialLatch.await(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                postSetIssued.set(true)
                cm.setTorchMode(cameraId, next)
                if (sawAnyCallback.get()) {
                    transitionLatch.await(180, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            } finally {
                runCatching { cm.unregisterTorchCallback(callback) }
                runCatching { thread.quitSafely() }
            }

            if (torchUnavailable.get()) {
                return ActionOutcome(false, "Flashlight is currently in use or unavailable.")
            }
            val observedState = latestState.get()
            if (sawAnyCallback.get() && !targetObserved.get() && observedState != next) {
                return ActionOutcome(
                    false,
                    "Flashlight state could not be verified (expected ${if (next) "on" else "off"}, reported ${observedState?.let { if (it) "on" else "off" } ?: "unknown"})."
                )
            }

            torchEnabled = next
            lastVerifiedTorchState = if (sawAnyCallback.get()) observedState else null
            val verifiedNote = if (sawAnyCallback.get() && (targetObserved.get() || observedState == next)) " (verified)" else ""
            ActionOutcome(true, if (next) "Flashlight turned on$verifiedNote." else "Flashlight turned off$verifiedNote.")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't toggle flashlight: ${e.message ?: "unavailable"}")
        }
    }

    fun verifyFlashlightState(expectedOn: Boolean): ActionOutcome {
        val cameraId = findFlashlightCameraId()
            ?: return ActionOutcome(false, "No camera flash hardware found on this device.")
        val overrideVerifier = torchStateVerifierOverride
        if (overrideVerifier != null) {
            val actual = overrideVerifier(cameraId, expectedOn)
            return if (actual == expectedOn) {
                ActionOutcome(true, "Verified flashlight is ${if (expectedOn) "on" else "off"}.")
            } else {
                ActionOutcome(false, "Flashlight verification failed (expected ${if (expectedOn) "on" else "off"}, actual ${actual ?: "unknown"}). ")
            }
        }
        val thread = android.os.HandlerThread("jarvis-torch-check").apply { start() }
        val handler = android.os.Handler(thread.looper)
        val latch = java.util.concurrent.CountDownLatch(1)
        val sawCallback = java.util.concurrent.atomic.AtomicBoolean(false)
        val unavailable = java.util.concurrent.atomic.AtomicBoolean(false)
        val actualState = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return ActionOutcome(false, "Camera service is unavailable.")
        val cb = object : CameraManager.TorchCallback() {
            override fun onTorchModeUnavailable(camId: String) {
                if (camId == cameraId) {
                    sawCallback.set(true)
                    unavailable.set(true)
                    latch.countDown()
                }
            }

            override fun onTorchModeChanged(camId: String, enabled: Boolean) {
                if (camId == cameraId) {
                    sawCallback.set(true)
                    unavailable.set(false)
                    actualState.set(enabled)
                    latch.countDown()
                }
            }
        }
        try {
            cm.registerTorchCallback(cb, handler)
            latch.await(120, java.util.concurrent.TimeUnit.MILLISECONDS)
        } finally {
            runCatching { cm.unregisterTorchCallback(cb) }
            runCatching { thread.quitSafely() }
        }
        if (unavailable.get()) {
            return ActionOutcome(false, "Flashlight verification failed: torch mode unavailable.")
        }
        if (sawCallback.get()) {
            val resolvedState = actualState.get()
            return if (resolvedState == expectedOn) {
                lastVerifiedTorchState = resolvedState
                ActionOutcome(true, "Verified flashlight is ${if (expectedOn) "on" else "off"}.")
            } else {
                ActionOutcome(false, "Flashlight verification failed: expected ${if (expectedOn) "on" else "off"}, reported ${resolvedState?.let { if (it) "on" else "off" } ?: "unknown"}.")
            }
        }
        return if (lastVerifiedTorchState == expectedOn || torchEnabled == expectedOn) {
            ActionOutcome(true, "Camera flash unit present and torch request ${if (expectedOn) "on" else "off"} completed.")
        } else {
            ActionOutcome(false, "Flashlight state does not match expected ${if (expectedOn) "on" else "off"}.")
        }
    }

    fun readVolumeState(): VolumeStateSnapshot? {
        volumeStateOverride?.let { return it.invoke() }
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            VolumeStateSnapshot(
                streamVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC),
                maxVolume = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1),
                isMuted = am.isStreamMute(AudioManager.STREAM_MUSIC),
                isFixed = am.isVolumeFixed
            )
        } catch (_: Exception) {
            null
        }
    }

    fun adjustVolume(direction: String, levelPercent: Int? = null): ActionOutcome {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return ActionOutcome(false, "Audio service is unavailable on this device.")
            if (am.isVolumeFixed) {
                return ActionOutcome(false, "Device volume is fixed by the system and cannot be adjusted.")
            }
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val beforeVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val wasMuted = am.isStreamMute(AudioManager.STREAM_MUSIC)

            when {
                levelPercent != null -> {
                    val target = ((levelPercent.coerceIn(0, 100) / 100f) * max).toInt()
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    val afterVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    if (afterVol == target) {
                        ActionOutcome(true, "Media volume set to ${levelPercent.coerceIn(0, 100)}% ($afterVol/$max).")
                    } else {
                        ActionOutcome(false, "Couldn't verify volume change (expected $target/$max, actual $afterVol/$max).")
                    }
                }
                direction == "up" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    val afterVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val isMutedNow = am.isStreamMute(AudioManager.STREAM_MUSIC)
                    when {
                        beforeVol >= max && afterVol >= max -> ActionOutcome(true, "Media volume is already at maximum ($afterVol/$max).")
                        afterVol > beforeVol || (wasMuted && !isMutedNow) -> ActionOutcome(true, "Turned media volume up ($afterVol/$max).")
                        else -> ActionOutcome(false, "Volume adjustment could not be verified (stayed at $afterVol/$max).")
                    }
                }
                direction == "down" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    val afterVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    when {
                        beforeVol <= 0 && afterVol <= 0 -> ActionOutcome(true, "Media volume is already at minimum (0/$max).")
                        afterVol < beforeVol -> ActionOutcome(true, "Turned media volume down ($afterVol/$max).")
                        else -> ActionOutcome(false, "Volume adjustment could not be verified (stayed at $afterVol/$max).")
                    }
                }
                direction == "mute" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    val afterVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val isMutedNow = am.isStreamMute(AudioManager.STREAM_MUSIC)
                    when {
                        wasMuted && (isMutedNow || afterVol == 0) -> ActionOutcome(true, "Media volume is already muted.")
                        isMutedNow || afterVol == 0 -> ActionOutcome(true, "Media volume muted.")
                        else -> ActionOutcome(false, "Mute could not be verified (media volume remained at $afterVol/$max).")
                    }
                }
                direction == "unmute" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    val afterVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val isMutedNow = am.isStreamMute(AudioManager.STREAM_MUSIC)
                    if (!isMutedNow) {
                        ActionOutcome(true, "Media volume unmuted ($afterVol/$max).")
                    } else {
                        ActionOutcome(false, "Unmute could not be verified (media volume is still muted).")
                    }
                }
                else -> ActionOutcome(false, "Unsupported volume adjustment.")
            }
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't adjust volume: ${e.message}")
        }
    }

    fun setDoNotDisturb(enable: Boolean): ActionOutcome {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return ActionOutcome(false, "Notification service is unavailable on this device.")
        if (!nm.isNotificationPolicyAccessGranted) {
            openSettingsScreen(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, "Do Not Disturb Access Settings")
            return ActionOutcome(false, "Opened Do Not Disturb access settings so you can grant permission.")
        }
        return try {
            val targetFilter = if (enable) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            nm.setInterruptionFilter(targetFilter)
            val currentFilter = nm.currentInterruptionFilter
            val verified = if (enable) {
                currentFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            } else {
                currentFilter == NotificationManager.INTERRUPTION_FILTER_ALL
            }
            if (verified) {
                ActionOutcome(true, if (enable) "Do Not Disturb enabled." else "Do Not Disturb disabled.")
            } else {
                ActionOutcome(false, "Do Not Disturb state change could not be verified (filter=$currentFilter).")
            }
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't update Do Not Disturb: ${e.message}")
        }
    }

    fun sendMediaKey(action: String): ActionOutcome {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val code = when (action) {
            "play_pause", "pause", "play" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return ActionOutcome(false, "Unknown media control: $action")
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return ActionOutcome(true, "Sent media $action.")
    }

    fun resolveMatchingApplications(nameOrPackage: String): List<ResolvedAppInfo> {
        val query = nameOrPackage.trim()
        if (query.isEmpty()) return emptyList()
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val exact = apps.filter {
            val label = it.loadLabel(pm).toString()
            label.equals(query, ignoreCase = true) || it.activityInfo.packageName.equals(query, ignoreCase = true)
        }
        val selected = if (exact.isNotEmpty()) {
            exact
        } else {
            apps.filter {
                val label = it.loadLabel(pm).toString()
                label.contains(query, ignoreCase = true)
            }
        }
        return selected.distinctBy { it.activityInfo.packageName }.map { info ->
            val label = info.loadLabel(pm).toString().ifBlank { info.activityInfo.packageName }
            ResolvedAppInfo(packageName = info.activityInfo.packageName, label = label)
        }
    }

    fun resolveApplication(nameOrPackage: String): ResolvedAppInfo? =
        resolveMatchingApplications(nameOrPackage).firstOrNull()

    fun openApplication(nameOrPackage: String): ActionOutcome {
        val query = nameOrPackage.trim()
        if (query.isEmpty()) return ActionOutcome(false, "Tell me which app to open.")
        val resolved = resolveApplication(query)
            ?: return ActionOutcome(false, "I couldn't find an app matching \"$query\".")
        val pm = context.packageManager
        val launch = pm.getLaunchIntentForPackage(resolved.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return ActionOutcome(false, "That app can't be launched directly.")
        return try {
            context.startActivity(launch)
            ActionOutcome(true, "Opened ${resolved.label}.")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't open ${resolved.label}: ${e.message}")
        }
    }

    fun openUrl(url: String): ActionOutcome {
        val normalized = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ActionOutcome(true, "Opened $normalized")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't open URL: ${e.message}")
        }
    }

    fun openSettingsScreen(action: String, label: String = "Android settings"): ActionOutcome {
        return try {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ActionOutcome(true, "Opened $label.")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't open $label: ${e.message ?: "unavailable"}")
        }
    }

    fun openBatterySettings(): ActionOutcome {
        val candidates = listOf(
            Settings.ACTION_BATTERY_SAVER_SETTINGS to "Battery Saver settings",
            Intent.ACTION_POWER_USAGE_SUMMARY to "Battery usage settings",
            Settings.ACTION_SETTINGS to "Android settings"
        )
        for ((action, label) in candidates) {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = runCatching { context.packageManager.resolveActivity(intent, 0) != null }.getOrDefault(false)
            if (resolved || action == Settings.ACTION_SETTINGS) {
                val res = openSettingsScreen(action, label)
                if (res.ok) return res
            }
        }
        return openSettingsScreen(Settings.ACTION_BATTERY_SAVER_SETTINGS, "Battery settings")
    }

    fun createAssistantRoleRequestIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val roleManager = runCatching { context.getSystemService(RoleManager::class.java) }.getOrNull()
            ?: return null
        val available = runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
        if (!available) return null
        return runCatching { roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) }.getOrNull()
    }

    internal fun buildDefaultAssistantSettingsCandidates(): List<Intent> = listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Intent("android.settings.VOICE_ASSISTANT_SETTINGS"),
        Intent("android.settings.ASSIST_GESTURE_SETTINGS"),
        Intent("miui.intent.action.PREFERRED_APP"),
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.applications.PreferredSettings")),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_SETTINGS)
    )

    private fun unwrapActivity(candidate: Context?): Activity? {
        var current = candidate
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    fun openDefaultAssistantSettings(hostContext: Context? = null): ActionOutcome {
        return launchSettingsCandidates(
            candidates = buildDefaultAssistantSettingsCandidates(),
            hostContext = hostContext,
            successMessage = "Opened Default Assistant settings.",
            failureMessage = "Couldn't open Default Assistant settings."
        )
    }

    fun openManageDefaultAppsSettings(hostContext: Context? = null): ActionOutcome {
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent("miui.intent.action.PREFERRED_APP"),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.applications.PreferredSettings")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_SETTINGS)
        )
        return launchSettingsCandidates(
            candidates = candidates,
            hostContext = hostContext,
            successMessage = "Opened Default Apps settings.",
            failureMessage = "Couldn't open Default Apps settings."
        )
    }

    private fun launchSettingsCandidates(
        candidates: List<Intent>,
        hostContext: Context?,
        successMessage: String,
        failureMessage: String
    ): ActionOutcome {
        val hostActivity = unwrapActivity(hostContext)
        val launchContext: Context = hostActivity ?: context

        fun tryStartCandidate(intent: Intent): Boolean {
            return try {
                val prepared = Intent(intent)
                if (hostActivity == null) {
                    prepared.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchContext.startActivity(prepared)
                true
            } catch (e: Exception) {
                Log.d("DeviceController", "Settings candidate failed: ${intent.action ?: intent.component}", e)
                false
            }
        }

        // Pass 1: Prefer intents that cleanly resolve on this device/OEM.
        for (intent in candidates) {
            val resolves = runCatching {
                context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
            }.getOrDefault(false)
            if (resolves && tryStartCandidate(intent)) {
                return ActionOutcome(true, successMessage)
            }
        }

        // Pass 2: Direct fallback (covers OEMs with package visibility filtering or test shadows).
        for (intent in candidates) {
            if (tryStartCandidate(intent)) {
                return ActionOutcome(true, successMessage)
            }
        }

        return ActionOutcome(false, failureMessage)
    }

    fun openHotspotSettings(enableHint: Boolean? = null): ActionOutcome {
        val candidates = listOf(
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent("android.settings.TETHER_SETTINGS"),
            Intent("android.settings.WIFI_AP_SETTINGS"),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.TetherSettings")),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.wifi.tether.WifiTetherSettings")),
            Intent(Settings.ACTION_SETTINGS)
        )
        val successMsg = when (enableHint) {
            true -> "Opened Hotspot settings to turn on Mobile Hotspot."
            false -> "Opened Hotspot settings to turn off Mobile Hotspot."
            else -> "Opened Hotspot settings."
        }
        return launchSettingsCandidates(
            candidates = candidates,
            hostContext = null,
            successMessage = successMsg,
            failureMessage = "Couldn't open Hotspot settings."
        )
    }

    fun setBluetoothEnabled(enable: Boolean): ActionOutcome {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter ?: BluetoothAdapter.getDefaultAdapter()
            ?: return ActionOutcome(false, "Bluetooth hardware is not available on this device.")

        return try {
            val currentlyEnabled = runCatching { adapter.isEnabled }.getOrDefault(false)
            if (enable) {
                if (currentlyEnabled) {
                    return ActionOutcome(true, "Bluetooth is already turned on.")
                }
                val directOk = runCatching {
                    @Suppress("DEPRECATION")
                    adapter.enable()
                }.getOrDefault(false)
                if (directOk) {
                    ActionOutcome(true, "Bluetooth turned on.")
                } else {
                    val promptIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(promptIntent)
                        ActionOutcome(true, "Requested to turn on Bluetooth. Please confirm on screen.")
                    } catch (_: Exception) {
                        openSettingsScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth Settings")
                        ActionOutcome(true, "Opened Bluetooth Settings to turn on Bluetooth.")
                    }
                }
            } else {
                if (!currentlyEnabled) {
                    return ActionOutcome(true, "Bluetooth is already turned off.")
                }
                val directOk = runCatching {
                    @Suppress("DEPRECATION")
                    adapter.disable()
                }.getOrDefault(false)
                if (directOk) {
                    ActionOutcome(true, "Bluetooth turned off.")
                } else {
                    openSettingsScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth Settings")
                    ActionOutcome(true, "Opened Bluetooth Settings to turn off Bluetooth.")
                }
            }
        } catch (e: Exception) {
            openSettingsScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth Settings")
            ActionOutcome(true, "Opened Bluetooth Settings.")
        }
    }

    fun setWifiEnabled(enable: Boolean): ActionOutcome {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return ActionOutcome(false, "Wi-Fi hardware is not available on this device.")

        return try {
            val currentlyEnabled = runCatching { wm.isWifiEnabled }.getOrDefault(false)
            if (enable) {
                if (currentlyEnabled) {
                    return ActionOutcome(true, "Wi-Fi is already turned on.")
                }
                val directOk = runCatching {
                    @Suppress("DEPRECATION")
                    wm.setWifiEnabled(true)
                }.getOrDefault(false)
                if (directOk) {
                    ActionOutcome(true, "Wi-Fi turned on.")
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val panelIntent = Intent(Settings.Panel.ACTION_WIFI)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            context.startActivity(panelIntent)
                            return ActionOutcome(true, "Opened Wi-Fi quick panel.")
                        } catch (_: Exception) {
                            // Fall through to settings
                        }
                    }
                    openSettingsScreen(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi Settings")
                    ActionOutcome(true, "Opened Wi-Fi Settings to turn on Wi-Fi.")
                }
            } else {
                if (!currentlyEnabled) {
                    return ActionOutcome(true, "Wi-Fi is already turned off.")
                }
                val directOk = runCatching {
                    @Suppress("DEPRECATION")
                    wm.setWifiEnabled(false)
                }.getOrDefault(false)
                if (directOk) {
                    ActionOutcome(true, "Wi-Fi turned off.")
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val panelIntent = Intent(Settings.Panel.ACTION_WIFI)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            context.startActivity(panelIntent)
                            return ActionOutcome(true, "Opened Wi-Fi quick panel.")
                        } catch (_: Exception) {
                            // Fall through to settings
                        }
                    }
                    openSettingsScreen(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi Settings")
                    ActionOutcome(true, "Opened Wi-Fi Settings to turn off Wi-Fi.")
                }
            }
        } catch (e: Exception) {
            openSettingsScreen(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi Settings")
            ActionOutcome(true, "Opened Wi-Fi Settings.")
        }
    }

    fun setTimer(seconds: Int, label: String = ""): ActionOutcome {
        if (seconds <= 0) return ActionOutcome(false, "Timer length must be at least 1 second.")
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val mins = seconds / 60
            val rem = seconds % 60
            val formatted = if (mins > 0 && rem == 0) "$mins minute" else "$seconds second"
            ActionOutcome(true, "Started a $formatted timer${if (label.isNotBlank()) " for $label" else ""}.")
        } catch (e: Exception) {
            ActionOutcome(false, "No Clock app available to start a timer: ${e.message}")
        }
    }

    fun setAlarm(hour: Int, minute: Int, label: String = "", days: List<Int> = emptyList()): ActionOutcome {
        if (hour !in 0..23 || minute !in 0..59) {
            return ActionOutcome(false, "Invalid alarm time ($hour:$minute).")
        }
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                if (days.isNotEmpty()) putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ActionOutcome(true, String.format(Locale.getDefault(), "Alarm set for %02d:%02d%s.", hour, minute, if (label.isNotBlank()) " ($label)" else ""))
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't set alarm: ${e.message}")
        }
    }

    fun showAlarms(): ActionOutcome = openClockView(AlarmClock.ACTION_SHOW_ALARMS, "Opened Clock alarms.")
    fun showTimers(): ActionOutcome {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) AlarmClock.ACTION_SHOW_TIMERS else AlarmClock.ACTION_SHOW_ALARMS
        return openClockView(action, "Opened Clock timers.")
    }

    private fun openClockView(action: String, successMsg: String): ActionOutcome {
        return try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ActionOutcome(true, successMsg)
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't open Clock: ${e.message}")
        }
    }

    fun navigateMaps(destination: String, mode: String = "driving"): ActionOutcome {
        if (destination.isBlank()) return ActionOutcome(false, "Where would you like directions to?")
        val modeCode = when (mode.lowercase()) {
            "walking", "walk" -> "w"
            "bicycling", "bike", "cycling" -> "b"
            else -> "d"
        }
        return try {
            val uri = Uri.parse("google.navigation:q=${Uri.encode(destination)}&mode=$modeCode")
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ActionOutcome(true, "Started navigation to $destination.")
        } catch (_: Exception) {
            openUrl("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination)}")
        }
    }

    fun playMedia(query: String, app: String = ""): ActionOutcome {
        if (query.isBlank()) return ActionOutcome(false, "Tell me what you want to play.")
        val intent = Intent("android.media.action.MEDIA_PLAY_FROM_SEARCH").apply {
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            when (app.lowercase()) {
                "spotify" -> setPackage("com.spotify.music")
                "youtube_music" -> setPackage("com.google.android.apps.youtube.music")
                "youtube" -> setPackage("com.google.android.youtube")
            }
        }
        return try {
            context.startActivity(intent)
            ActionOutcome(true, "Playing \"$query\"${if (app.isNotBlank()) " on $app" else ""}.")
        } catch (_: Exception) {
            openUrl("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
        }
    }

    private sealed interface ContactLookupResult {
        data class Resolved(val displayName: String, val phoneNumber: String) : ContactLookupResult
        data object PermissionMissing : ContactLookupResult
        data object NotFound : ContactLookupResult
    }

    fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }

    private fun resolveContactTarget(rawTarget: String): ContactLookupResult {
        val clean = rawTarget.trim()
        if (clean.isEmpty()) return ContactLookupResult.NotFound
        val hasLetters = clean.any { it.isLetter() }
        val digitCount = clean.count { it.isDigit() }
        if (!hasLetters && digitCount >= 3) {
            return ContactLookupResult.Resolved(displayName = clean, phoneNumber = clean)
        }
        if (!hasContactsPermission()) {
            return ContactLookupResult.PermissionMissing
        }
        return try {
            var exactMatch: Pair<String, String>? = null
            var exactPrimary = false
            var partialMatch: Pair<String, String>? = null
            var partialPrimary = false
            val queryTokens = clean.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotBlank() }

            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
                    ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
                ),
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val superCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY)
                val primCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_PRIMARY)
                while (cursor.moveToNext()) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val num = if (numCol >= 0) cursor.getString(numCol)?.trim().orEmpty() else ""
                    if (num.isBlank()) continue
                    val isPrimary = (superCol >= 0 && cursor.getInt(superCol) == 1) ||
                        (primCol >= 0 && cursor.getInt(primCol) == 1)
                    if (name.equals(clean, ignoreCase = true)) {
                        if (exactMatch == null || (isPrimary && !exactPrimary)) {
                            exactMatch = name to num
                            exactPrimary = isPrimary
                        }
                    } else {
                        val lowerName = name.lowercase(Locale.ROOT)
                        val isPartial = lowerName.contains(clean.lowercase(Locale.ROOT)) ||
                            (queryTokens.isNotEmpty() && queryTokens.all { lowerName.contains(it) })
                        if (isPartial && (partialMatch == null || (isPrimary && !partialPrimary))) {
                            partialMatch = name to num
                            partialPrimary = isPrimary
                        }
                    }
                }
            }

            val best = exactMatch ?: partialMatch
            if (best != null) {
                ContactLookupResult.Resolved(displayName = best.first.ifBlank { clean }, phoneNumber = best.second)
            } else {
                ContactLookupResult.NotFound
            }
        } catch (_: Exception) {
            ContactLookupResult.NotFound
        }
    }

    fun dialNumberOrTarget(target: String): ActionOutcome {
        val clean = target.trim()
        if (clean.isEmpty()) return ActionOutcome(false, "Who should I call?")
        val phoneNumber: String
        val displayTarget: String
        when (val lookup = resolveContactTarget(clean)) {
            is ContactLookupResult.Resolved -> {
                phoneNumber = lookup.phoneNumber
                displayTarget = if (lookup.displayName.equals(lookup.phoneNumber, ignoreCase = true)) {
                    lookup.phoneNumber
                } else {
                    "${lookup.displayName} (${lookup.phoneNumber})"
                }
            }
            ContactLookupResult.PermissionMissing -> {
                return ActionOutcome(
                    false,
                    "Contacts permission is needed to find \"$clean\" in your saved contacts. Grant Contacts permission in Settings or tell me the phone number."
                )
            }
            ContactLookupResult.NotFound -> {
                return ActionOutcome(
                    false,
                    "I couldn't find a saved contact named \"$clean\" with a phone number."
                )
            }
        }

        val sanitizedDial = phoneNumber.filter { it.isDigit() || it == '+' || it == '*' || it == '#' || it == ',' || it == ';' }
            .ifBlank { phoneNumber }
        return try {
            val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val encodedDial = Uri.encode(sanitizedDial, "+*#,;")
            val intent = if (hasCallPerm) {
                Intent(Intent.ACTION_CALL, Uri.parse("tel:$encodedDial"))
            } else {
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$encodedDial"))
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            if (hasCallPerm) {
                ActionOutcome(true, "Calling $displayTarget...")
            } else {
                ActionOutcome(true, "Opened phone dialer for $displayTarget.")
            }
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't place call: ${e.message}")
        }
    }

    fun composeMessage(to: String, body: String, app: String = "sms"): ActionOutcome {
        val cleanTo = to.trim()
        if (cleanTo.isEmpty()) return ActionOutcome(false, "Who should I send the message to?")

        val resolvedNumber: String
        val displayTarget: String
        when (val lookup = resolveContactTarget(cleanTo)) {
            is ContactLookupResult.Resolved -> {
                resolvedNumber = lookup.phoneNumber
                displayTarget = lookup.displayName.ifBlank { lookup.phoneNumber }
            }
            ContactLookupResult.PermissionMissing -> {
                return ActionOutcome(
                    false,
                    "Contacts permission is needed to find \"$cleanTo\" in your saved contacts, or tell me their phone number."
                )
            }
            ContactLookupResult.NotFound -> {
                return ActionOutcome(
                    false,
                    "I couldn't find a saved contact named \"$cleanTo\" with a phone number."
                )
            }
        }

        return try {
            if (app.equals("whatsapp", ignoreCase = true) && resolvedNumber.any { it.isDigit() }) {
                val digits = resolvedNumber.filter { it.isDigit() }
                val uri = Uri.parse("https://wa.me/$digits?text=${Uri.encode(body)}")
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ActionOutcome(true, "Opened WhatsApp message to $displayTarget: \"$body\"")
            } else if (app.equals("sms", ignoreCase = true) && resolvedNumber.any { it.isDigit() } && ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(android.telephony.SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    android.telephony.SmsManager.getDefault()
                }
                smsManager?.sendTextMessage(resolvedNumber, null, body, null, null)
                ActionOutcome(true, "Sent SMS to $displayTarget: \"$body\"")
            } else {
                val uri = Uri.parse("smsto:${Uri.encode(resolvedNumber)}")
                val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
                    putExtra("sms_body", body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                ActionOutcome(true, "Prepared message to $displayTarget.")
            }
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't send/prepare message: ${e.message}")
        }
    }

    fun readClipboard(): String {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun listGrantedFolder(treeUriStr: String): List<String> {
        if (treeUriStr.isBlank()) return emptyList()
        return try {
            val treeUri = Uri.parse(treeUriStr)
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val result = mutableListOf<String>()
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
                null,
                null,
                null
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext() && result.size < 40) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else continue
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else ""
                    val suffix = if (mime == DocumentsContract.Document.MIME_TYPE_DIR) "/" else ""
                    result.add("$name$suffix")
                }
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun readGrantedFileText(treeUriStr: String, fileName: String): ActionOutcome {
        if (treeUriStr.isBlank()) {
            return ActionOutcome(false, "No folder granted yet. Pick a folder in Settings -> Files first.")
        }
        return try {
            val treeUri = Uri.parse(treeUriStr)
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            var matchedDocId: String? = null
            var matchedName = fileName
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol)
                    if (name.equals(fileName, ignoreCase = true) || name.contains(fileName, ignoreCase = true)) {
                        matchedDocId = cursor.getString(idCol)
                        matchedName = name
                        break
                    }
                }
            }
            val id = matchedDocId ?: return ActionOutcome(false, "File \"$fileName\" wasn't found in your granted folder.")
            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            val content = context.contentResolver.openInputStream(fileUri)?.bufferedReader()?.use { reader ->
                val buf = CharArray(8000)
                val read = reader.read(buf)
                if (read > 0) String(buf, 0, read) else ""
            }.orEmpty()
            ActionOutcome(true, "Contents of $matchedName:\n$content")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't read file: ${e.message}")
        }
    }

    fun deleteGrantedFile(treeUriStr: String, fileName: String): ActionOutcome {
        if (treeUriStr.isBlank()) {
            return ActionOutcome(false, "No folder granted yet. Pick a folder in Settings -> Files first.")
        }
        return try {
            val treeUri = Uri.parse(treeUriStr)
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            var matchedDocId: String? = null
            var matchedName = fileName
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol)
                    if (name.equals(fileName, ignoreCase = true) || name.contains(fileName, ignoreCase = true)) {
                        matchedDocId = cursor.getString(idCol)
                        matchedName = name
                        break
                    }
                }
            }
            val id = matchedDocId ?: return ActionOutcome(false, "File \"$fileName\" wasn't found in your granted folder.")
            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            val deleted = DocumentsContract.deleteDocument(context.contentResolver, fileUri)
            if (deleted) ActionOutcome(true, "Deleted file \"$matchedName\" from granted folder.")
            else ActionOutcome(false, "Could not delete file \"$matchedName\".")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't delete file: ${e.message}")
        }
    }

    fun requestUninstallApplication(nameOrPackage: String): ActionOutcome {
        val query = nameOrPackage.trim()
        if (query.isEmpty()) return ActionOutcome(false, "Tell me which app to uninstall.")
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val match = apps.firstOrNull {
            val label = it.loadLabel(pm).toString()
            label.equals(query, ignoreCase = true) || it.activityInfo.packageName.equals(query, ignoreCase = true)
        } ?: apps.firstOrNull {
            val label = it.loadLabel(pm).toString()
            label.contains(query, ignoreCase = true)
        }
        val targetPkg = match?.activityInfo?.packageName ?: query
        return try {
            val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$targetPkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ActionOutcome(true, "Prompted uninstallation for ${match?.loadLabel(pm) ?: targetPkg}.")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't prompt uninstall: ${e.message}")
        }
    }

    fun hasCalendarPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    }

    fun readTodaysCalendarEvents(): List<AgendaItem> {
        if (!hasCalendarPermission()) return emptyList()
        val cal = Calendar.getInstance()
        val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        val startMs = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1)
        val endMs = cal.timeInMillis

        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val items = mutableListOf<AgendaItem>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(startMs.toString())
                .appendPath(endMs.toString())
                .build()
            context.contentResolver.query(
                uri,
                arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                while (cursor.moveToNext() && items.size < 20) {
                    val title = cursor.getString(titleIdx)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val allDay = cursor.getInt(allDayIdx) == 1
                    val timeLabel = if (allDay) "All day" else timeFmt.format(Date(cursor.getLong(beginIdx)))
                    items.add(AgendaItem(dayKey = dayKey, timeLabel = timeLabel, task = title, source = "calendar"))
                }
            }
        } catch (_: Exception) {
            // Keep graceful empty list if calendar provider is unavailable
        }
        return items
    }

    fun insertCalendarEvent(title: String, startMs: Long): ActionOutcome {
        return try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 3_600_000L)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ActionOutcome(true, "Opened calendar event editor for \"$title\".")
        } catch (e: Exception) {
            ActionOutcome(false, "Couldn't open Calendar: ${e.message}")
        }
    }
}
