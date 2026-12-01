package com.jarvis.app.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.app.ui.JarvisViewModel
import com.jarvis.app.ui.theme.LocalJarvisColors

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

    val hasMic = remember(context) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.showBanner("Microphone permission granted.")
    }

    BackHandler(onBack = onClose)

    Surface(
        color = hud.background.copy(alpha = 0.98f),
        modifier = Modifier.fillMaxSize()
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
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                item {
                    Text(
                        text = "Welcome to J.A.R.V.I.S",
                        style = MaterialTheme.typography.headlineMedium,
                        color = hud.textPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Configure core assistant permissions for hands-free voice control, screen reading, and device automation.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = hud.textSecondary
                    )
                }

                // 1. Microphone
                item {
                    PermissionCard(
                        title = "Microphone (Voice Conversation)",
                        description = "Required for continuous listening, wake words, and voice commands.",
                        isGranted = hasMic,
                        testTagPrefix = "mic_permission",
                        onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        actionLabel = "Grant Microphone"
                    )
                }

                // 2. Accessibility
                item {
                    PermissionCard(
                        title = "Accessibility Phone Control",
                        description = "Enables automated navigation, app search, UI tapping, scrolling, and screen reading.",
                        isGranted = accessibilityConnected,
                        isWarning = accessibilityEnabled && !accessibilityConnected,
                        testTagPrefix = "accessibility_permission",
                        onAction = { viewModel.openAccessibilitySettings() },
                        actionLabel = if (accessibilityEnabled) "Reconnect Accessibility" else "Enable Accessibility"
                    )
                }

                // 3. Notification Access
                item {
                    PermissionCard(
                        title = "Notification Reader",
                        description = "Allows JARVIS to read and summarize incoming notifications safely.",
                        isGranted = notificationConnected,
                        isWarning = notificationEnabled && !notificationConnected,
                        testTagPrefix = "notification_permission",
                        onAction = { viewModel.openNotificationListenerSettings() },
                        actionLabel = "Notification Settings"
                    )
                }

                // 4. Default Assistant Role
                item {
                    PermissionCard(
                        title = "Default Assistant Role",
                        description = "Set J.A.R.V.I.S as your device's voice assistant for system invocation.",
                        isGranted = false,
                        testTagPrefix = "assistant_role",
                        onAction = { viewModel.openDefaultAssistantSettings() },
                        actionLabel = "Default Assistant Settings"
                    )
                }

                item {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = onClose,
                            modifier = Modifier
                                .weight(1f)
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
                                .testTag("onboarding_finish_button")
                        ) {
                            Text("Get Started")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    description: String,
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
    val badgeText = when {
        isGranted -> "Active & Granted"
        isWarning -> "Enabled (Disconnected)"
        else -> "Not Granted"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(hud.surfacePanel.copy(alpha = 0.9f))
            .border(1.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(16.dp)
            .testTag("${testTagPrefix}_card")
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (isGranted) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                    contentDescription = badgeText,
                    tint = badgeColor,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = hud.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    modifier = Modifier.testTag("${testTagPrefix}_status")
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = hud.textSecondary
            )
            if (!isGranted) {
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hud.accent.copy(alpha = 0.85f),
                        contentColor = hud.background
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("${testTagPrefix}_action_button")
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
