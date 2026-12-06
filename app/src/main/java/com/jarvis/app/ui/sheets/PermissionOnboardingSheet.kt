package com.jarvis.app.ui.sheets

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Message
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.app.ui.JarvisViewModel
import com.jarvis.app.ui.theme.LocalJarvisColors

internal fun isRuntimePermissionGranted(context: Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

internal fun isNotificationPostPermissionGranted(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        isRuntimePermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)
    } else {
        true
    }
}

internal fun isLocationPermissionGranted(context: Context): Boolean {
    return isRuntimePermissionGranted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
        isRuntimePermissionGranted(context, Manifest.permission.ACCESS_COARSE_LOCATION)
}

internal fun isDndPolicyGranted(context: Context): Boolean {
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    return runCatching { nm?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)
}

internal fun isDefaultAssistantHeld(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = runCatching { context.getSystemService(RoleManager::class.java) }.getOrNull()
        if (roleManager != null) {
            val isHeld = runCatching { roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
            if (isHeld) return true
        }
    }
    val assistantSetting = runCatching {
        Settings.Secure.getString(context.contentResolver, "assistant")
    }.getOrNull().orEmpty()
    val voiceInteractionSetting = runCatching {
        Settings.Secure.getString(context.contentResolver, "voice_interaction_service")
    }.getOrNull().orEmpty()
    val pkg = context.packageName
    return assistantSetting.contains(pkg, ignoreCase = true) ||
        voiceInteractionSetting.contains(pkg, ignoreCase = true)
}

internal fun missingRuntimePermissionsForOnboarding(context: Context): List<String> {
    val candidates = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.READ_CONTACTS)
    }
    return candidates.filter { perm ->
        if (perm == Manifest.permission.ACCESS_COARSE_LOCATION &&
            isRuntimePermissionGranted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        ) {
            false
        } else {
            !isRuntimePermissionGranted(context, perm)
        }
    }
}

@Composable
fun PermissionOnboardingSheet(
    viewModel: JarvisViewModel,
    onClose: () -> Unit
) {
    val hud = LocalJarvisColors.current
    val context = LocalContext.current

    val accessibilityEnabled by viewModel.accessibilityEnabled.collectAsStateWithLifecycle()
    val accessibilityConnected by viewModel.accessibilityConnected.collectAsStateWithLifecycle()
    val notificationEnabled by viewModel.notificationAccessEnabled.collectAsStateWithLifecycle()
    val notificationConnected by viewModel.notificationListenerConnected.collectAsStateWithLifecycle()
    val refreshTick by viewModel.permissionRefreshTick.collectAsStateWithLifecycle()

    val hasMic = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.RECORD_AUDIO)
    }
    val hasPostNotifications = remember(refreshTick) {
        isNotificationPostPermissionGranted(context)
    }
    val hasLocation = remember(refreshTick) {
        isLocationPermissionGranted(context)
    }
    val hasCalendar = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.READ_CALENDAR)
    }
    val hasCamera = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.CAMERA)
    }
    val hasCall = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.CALL_PHONE)
    }
    val hasSms = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.SEND_SMS)
    }
    val hasContacts = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.READ_CONTACTS)
    }
    val hasDefaultAssistant = remember(refreshTick) {
        isDefaultAssistantHeld(context)
    }
    val hasDndPolicy = remember(refreshTick) {
        isDndPolicyGranted(context)
    }
    val missingRuntimePerms = remember(refreshTick) {
        missingRuntimePermissionsForOnboarding(context)
    }

    val handlePermissionResults: (Map<String, Boolean>) -> Unit = { results ->
        viewModel.markPermissionsUpdated()
        if (results[Manifest.permission.READ_CALENDAR] == true) {
            viewModel.updateBrain { it.copy(calendarSyncEnabled = true) }
            viewModel.refreshCalendarIfEnabled()
        }
        if (
            results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            viewModel.refreshTelemetryAndWeather()
        }
    }

    val multiplePermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        handlePermissionResults(results)
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.RECORD_AUDIO to granted))
        if (granted) {
            viewModel.showBanner("Microphone permission granted.")
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.POST_NOTIFICATIONS to granted))
    }

    val calendarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.READ_CALENDAR to granted))
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.CAMERA to granted))
    }

    val callLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.CALL_PHONE to granted))
    }

    val smsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.SEND_SMS to granted))
    }

    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResults(mapOf(Manifest.permission.READ_CONTACTS to granted))
    }

    var rolePromptLaunchedAtMs by remember { mutableLongStateOf(0L) }
    val assistantRoleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.markPermissionsUpdated()
        val granted = result.resultCode == Activity.RESULT_OK || isDefaultAssistantHeld(context)
        if (granted) {
            viewModel.showBanner("JARVIS is now set as your Default Assistant.")
        } else {
            val elapsed = System.currentTimeMillis() - rolePromptLaunchedAtMs
            if (rolePromptLaunchedAtMs > 0L && elapsed < 800L) {
                val outcome = viewModel.openDefaultAssistantSettings(context)
                viewModel.showBanner(
                    if (outcome.ok) "Opening Default Assistant settings... Select JARVIS."
                    else outcome.summary
                )
            }
        }
        rolePromptLaunchedAtMs = 0L
    }

    // Automatically surface Android's native permission pop-ups on first app open.
    LaunchedEffect(Unit) {
        if (!viewModel.hasAutoPromptedRuntimePermissions()) {
            viewModel.markAutoPromptedRuntimePermissions()
            val missing = missingRuntimePermissionsForOnboarding(context)
            if (missing.isNotEmpty()) {
                multiplePermissionsLauncher.launch(missing.toTypedArray())
            }
        }
    }

    // Keep unused singlePermissionLauncher suppressed or removed cleanly
    val totalChecks = 12
    val activeCount = listOf(
        hasMic,
        hasPostNotifications,
        hasLocation,
        hasCalendar,
        hasCamera,
        hasCall,
        hasSms,
        hasContacts,
        hasDefaultAssistant,
        accessibilityConnected,
        notificationConnected,
        hasDndPolicy
    ).count { it }

    BackHandler(onBack = onClose)

    Surface(
        color = hud.background.copy(alpha = 0.98f),
        modifier = Modifier
            .fillMaxSize()
            .testTag("permission_onboarding_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = "Permissions Setup",
                                tint = hud.accent,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = "Permissions Setup",
                                style = MaterialTheme.typography.headlineSmall,
                                color = hud.textPrimary
                            )
                        }
                        Text(
                            text = "Allow the Android permission pop-ups now so voice mode, weather, calendar, and automation work right away without digging through Settings.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = hud.textSecondary
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(hud.surfacePanel.copy(alpha = 0.85f))
                                .border(1.dp, hud.borderSubtle, RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "$activeCount of $totalChecks permissions active",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (activeCount == totalChecks) hud.success else hud.accent,
                                modifier = Modifier.testTag("onboarding_summary_text")
                            )
                            if (missingRuntimePerms.isNotEmpty()) {
                                Button(
                                    onClick = {
                                        multiplePermissionsLauncher.launch(missingRuntimePerms.toTypedArray())
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = hud.accent,
                                        contentColor = hud.background
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("onboarding_request_all_button")
                                ) {
                                    Text("Allow Pop-ups")
                                }
                            }
                        }
                    }
                }

                // 1. Microphone
                item {
                    PermissionCard(
                        icon = Icons.Rounded.Mic,
                        title = "Microphone",
                        description = "Used for Voice Mode, wake listening, and speech commands.",
                        deniedImpact = "Voice commands and hands-free speaking stay unavailable (text chat still works).",
                        statusText = if (hasMic) "Granted" else "Not granted",
                        isGranted = hasMic,
                        testTagPrefix = "mic_permission",
                        onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        actionLabel = "Allow Microphone"
                    )
                }

                // 2. Notifications (Android 13+ runtime prompt)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    item {
                        PermissionCard(
                            icon = Icons.Rounded.Notifications,
                            title = "Notifications",
                            description = "Shows active background voice session status and scheduled routine reminders.",
                            deniedImpact = "Routine alerts and background voice controls cannot post Android notifications.",
                            statusText = if (hasPostNotifications) "Granted" else "Not granted",
                            isGranted = hasPostNotifications,
                            testTagPrefix = "post_notifications_permission",
                            onAction = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            actionLabel = "Allow Notifications"
                        )
                    }
                } else {
                    item {
                        PermissionCard(
                            icon = Icons.Rounded.Notifications,
                            title = "Notifications",
                            description = "Shows active background voice session status and scheduled routine reminders.",
                            deniedImpact = "",
                            statusText = "Granted",
                            isGranted = true,
                            testTagPrefix = "post_notifications_permission",
                            onAction = {},
                            actionLabel = "Granted"
                        )
                    }
                }

                // 3. Location
                item {
                    PermissionCard(
                        icon = Icons.Rounded.LocationOn,
                        title = "Location",
                        description = "Provides local GPS weather and nearby place awareness.",
                        deniedImpact = "Weather and nearby context fall back to your pinned city or IP estimate.",
                        statusText = if (hasLocation) "Granted" else "Not granted",
                        isGranted = hasLocation,
                        testTagPrefix = "location_permission",
                        onAction = {
                            multiplePermissionsLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        actionLabel = "Allow Location"
                    )
                }

                // 4. Calendar
                item {
                    PermissionCard(
                        icon = Icons.Rounded.CalendarToday,
                        title = "Calendar",
                        description = "Reads today's Android Calendar events into Today's Agenda.",
                        deniedImpact = "Today's Agenda will not sync events from your Android Calendar.",
                        statusText = if (hasCalendar) "Granted" else "Not granted",
                        isGranted = hasCalendar,
                        testTagPrefix = "calendar_permission",
                        onAction = { calendarLauncher.launch(Manifest.permission.READ_CALENDAR) },
                        actionLabel = "Allow Calendar"
                    )
                }

                // 5. Camera
                item {
                    PermissionCard(
                        icon = Icons.Rounded.CameraAlt,
                        title = "Camera",
                        description = "Powers Hands-Free camera gestures and voice-triggered photo capture.",
                        deniedImpact = "Camera gesture controls and hands-free photo capture remain unavailable.",
                        statusText = if (hasCamera) "Granted" else "Not granted",
                        isGranted = hasCamera,
                        testTagPrefix = "camera_permission",
                        onAction = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                        actionLabel = "Allow Camera"
                    )
                }

                // Phone Call
                item {
                    PermissionCard(
                        icon = Icons.Rounded.Phone,
                        title = "Phone Calling",
                        description = "Allows J.A.R.V.I.S to place phone calls directly when you ask.",
                        deniedImpact = "Calls will open in dialer mode requiring manual tapping.",
                        statusText = if (hasCall) "Granted" else "Not granted",
                        isGranted = hasCall,
                        testTagPrefix = "call_permission",
                        onAction = { callLauncher.launch(Manifest.permission.CALL_PHONE) },
                        actionLabel = "Allow Phone Calls"
                    )
                }

                // SMS Messaging
                item {
                    PermissionCard(
                        icon = Icons.Rounded.Message,
                        title = "SMS Messaging",
                        description = "Allows Jarvis to send SMS text messages directly when you ask.",
                        deniedImpact = "SMS messages will be prepared in your messaging app for manual sending.",
                        statusText = if (hasSms) "Granted" else "Not granted",
                        isGranted = hasSms,
                        testTagPrefix = "sms_permission",
                        onAction = { smsLauncher.launch(Manifest.permission.SEND_SMS) },
                        actionLabel = "Allow SMS Sending"
                    )
                }

                // Contacts
                item {
                    PermissionCard(
                        icon = Icons.Rounded.Contacts,
                        title = "Contacts",
                        description = "Lets Jarvis look up saved contact names to place phone calls and send messages.",
                        deniedImpact = "Calling or messaging by contact name won't find saved numbers without speaking the digits.",
                        statusText = if (hasContacts) "Granted" else "Not granted",
                        isGranted = hasContacts,
                        testTagPrefix = "contacts_permission",
                        onAction = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) },
                        actionLabel = "Allow Contacts"
                    )
                }

                // 6. Default Assistant Role (System Role popup on Android 10+)
                item {
                    PermissionCard(
                        icon = Icons.Rounded.Assistant,
                        title = "Default Assistant Role",
                        description = "Lets Android launch J.A.R.V.I.S from the system assistant gesture or button.",
                        deniedImpact = "Device power/home assistant shortcut won't invoke J.A.R.V.I.S automatically.",
                        statusText = if (hasDefaultAssistant) "Granted" else "Not granted",
                        isGranted = hasDefaultAssistant,
                        testTagPrefix = "assistant_role",
                        onAction = {
                            var launchedRolePopup = false
                            val intent = viewModel.createAssistantRoleRequestIntent()
                            if (intent != null) {
                                launchedRolePopup = runCatching {
                                    rolePromptLaunchedAtMs = System.currentTimeMillis()
                                    assistantRoleLauncher.launch(intent)
                                    viewModel.showBanner("Select JARVIS as your default assistant.")
                                    true
                                }.getOrDefault(false)
                            }
                            if (!launchedRolePopup) {
                                rolePromptLaunchedAtMs = 0L
                                val outcome = viewModel.openDefaultAssistantSettings(context)
                                viewModel.showBanner(
                                    if (outcome.ok) "Opening Default Assistant settings... Select JARVIS."
                                    else outcome.summary
                                )
                            }
                        },
                        actionLabel = "Set Default Assistant"
                    )
                }

                // 7. Accessibility Phone Control
                item {
                    val a11yStatus = when {
                        accessibilityConnected -> "Granted"
                        accessibilityEnabled -> "Enabled (Disconnected)"
                        else -> "Not granted"
                    }
                    PermissionCard(
                        icon = Icons.Rounded.AccessibilityNew,
                        title = "Accessibility Phone Control",
                        description = "Optional system service for reading active screens and automating UI taps/swipes.",
                        deniedImpact = "Cross-app screen reading, UI tapping, and accessibility gestures will stay disabled.",
                        statusText = a11yStatus,
                        isGranted = accessibilityConnected,
                        isWarning = accessibilityEnabled && !accessibilityConnected,
                        testTagPrefix = "accessibility_permission",
                        onAction = { viewModel.openAccessibilitySettings() },
                        actionLabel = if (accessibilityEnabled) "Reconnect Accessibility" else "Enable Accessibility"
                    )
                }

                // 8. Notification Reader
                item {
                    val notifReaderStatus = when {
                        notificationConnected -> "Granted"
                        notificationEnabled -> "Enabled (Disconnected)"
                        else -> "Not granted"
                    }
                    PermissionCard(
                        icon = Icons.Rounded.NotificationsActive,
                        title = "Notification Reader",
                        description = "Optional system service allowing J.A.R.V.I.S to read non-sensitive notifications aloud.",
                        deniedImpact = "J.A.R.V.I.S cannot read or summarize incoming app notifications.",
                        statusText = notifReaderStatus,
                        isGranted = notificationConnected,
                        isWarning = notificationEnabled && !notificationConnected,
                        testTagPrefix = "notification_permission",
                        onAction = { viewModel.openNotificationListenerSettings() },
                        actionLabel = if (notificationEnabled) "Reconnect Reader" else "Enable Notification Reader"
                    )
                }

                // 9. Do Not Disturb Policy
                item {
                    PermissionCard(
                        icon = Icons.Rounded.DoNotDisturbOn,
                        title = "Do Not Disturb Control",
                        description = "Allows voice commands to toggle Silent and Do Not Disturb modes.",
                        deniedImpact = "Toggling Do Not Disturb or Silent mode directly is blocked by Android.",
                        statusText = if (hasDndPolicy) "Granted" else "Not granted",
                        isGranted = hasDndPolicy,
                        testTagPrefix = "dnd_permission",
                        onAction = { viewModel.openDndPolicySettings() },
                        actionLabel = "Allow DND Access"
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .background(hud.background.copy(alpha = 0.96f))
                    .border(1.dp, hud.borderSubtle)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("onboarding_skip_button")
                ) {
                    Text("Skip for Now")
                }
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hud.accent,
                        contentColor = hud.background
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("onboarding_finish_button")
                ) {
                    Text("Continue")
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    icon: ImageVector,
    title: String,
    description: String,
    deniedImpact: String,
    statusText: String,
    isGranted: Boolean,
    isWarning: Boolean = false,
    testTagPrefix: String,
    onAction: () -> Unit,
    actionLabel: String
) {
    val hud = LocalJarvisColors.current
    val badgeColor = when {
        isGranted -> hud.success
        isWarning -> hud.warning
        else -> hud.danger
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(hud.surfacePanel.copy(alpha = 0.92f))
            .border(1.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("${testTagPrefix}_card")
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (isGranted) hud.success else hud.accent,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = hud.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (isGranted) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                        contentDescription = statusText,
                        tint = badgeColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.testTag("${testTagPrefix}_status")
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = hud.textSecondary
            )
            if (!isGranted && deniedImpact.isNotBlank()) {
                Text(
                    text = "If not granted: $deniedImpact",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isWarning) hud.warning else hud.textSecondary
                )
            }
            if (!isGranted) {
                Spacer(Modifier.height(2.dp))
                Button(
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hud.accent.copy(alpha = 0.9f),
                        contentColor = hud.background
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("${testTagPrefix}_action_button")
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
