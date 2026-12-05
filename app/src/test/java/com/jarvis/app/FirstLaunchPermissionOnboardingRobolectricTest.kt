package com.jarvis.app

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.domain.model.OverlayType
import com.jarvis.app.domain.model.ScreenConfig
import com.jarvis.app.ui.JarvisViewModel
import com.jarvis.app.ui.sheets.PermissionOnboardingSheet
import com.jarvis.app.ui.sheets.SettingsSheet
import com.jarvis.app.ui.sheets.isDefaultAssistantHeld
import com.jarvis.app.ui.sheets.isDndPolicyGranted
import com.jarvis.app.ui.sheets.isLocationPermissionGranted
import com.jarvis.app.ui.sheets.isNotificationPostPermissionGranted
import com.jarvis.app.ui.sheets.isRuntimePermissionGranted
import com.jarvis.app.ui.sheets.missingRuntimePermissionsForOnboarding
import com.jarvis.app.ui.theme.JarvisTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FirstLaunchPermissionOnboardingRobolectricTest {

    private fun pumpUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper(16L, java.util.concurrent.TimeUnit.MILLISECONDS)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10L)
        }
        ShadowLooper.idleMainLooper(16L, java.util.concurrent.TimeUnit.MILLISECONDS)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
    }

    @Test
    fun `first launch auto opens PermissionOnboardingSheet and triggers runtime permission popups`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN))
        val activity = controller.setup().get()
        val vm = ViewModelProvider(activity)[JarvisViewModel::class.java]

        try {
            pumpUntil {
                vm.firstLaunchPermissionSetupNeeded.value != null &&
                    vm.activeOverlay.value == OverlayType.PERMISSION_ONBOARDING &&
                    vm.hasAutoPromptedRuntimePermissions()
            }

            assertEquals(true, vm.firstLaunchPermissionSetupNeeded.value)
            assertEquals(OverlayType.PERMISSION_ONBOARDING, vm.activeOverlay.value)
            assertTrue(vm.hasAutoPromptedRuntimePermissions())

            val permissionRequest = Shadows.shadowOf(activity).lastRequestedPermission
            assertNotNull("Expected native Android permission popup request on first launch", permissionRequest)
            val requestedPerms = permissionRequest
                ?.requestedPermissions
                ?.toSet()
                .orEmpty()
            assertTrue(requestedPerms.contains(Manifest.permission.RECORD_AUDIO))
            assertTrue(requestedPerms.contains(Manifest.permission.POST_NOTIFICATIONS))
            assertTrue(requestedPerms.contains(Manifest.permission.ACCESS_FINE_LOCATION))
            assertTrue(requestedPerms.contains(Manifest.permission.READ_CALENDAR))
            assertTrue(requestedPerms.contains(Manifest.permission.READ_CONTACTS))
            assertTrue(requestedPerms.contains(Manifest.permission.CAMERA))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `completing onboarding persists across resetScreenDefaults and suppresses repeat prompts`() {
        val firstController = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN))
        val firstActivity = firstController.setup().get()
        val vm = ViewModelProvider(firstActivity)[JarvisViewModel::class.java]

        try {
            pumpUntil { vm.activeOverlay.value == OverlayType.PERMISSION_ONBOARDING }
            assertEquals(OverlayType.PERMISSION_ONBOARDING, vm.activeOverlay.value)
            vm.completePermissionOnboarding()
            pumpUntil {
                vm.firstLaunchPermissionSetupNeeded.value == false &&
                    vm.screenConfig.value.permissionOnboardingCompleted &&
                    vm.activeOverlay.value == OverlayType.NONE
            }

            // Resetting HUD look/defaults must not re-trigger first-launch permission onboarding.
            vm.resetScreenDefaults()
            pumpUntil { vm.screenConfig.value.look == ScreenConfig().look }
            assertTrue(vm.screenConfig.value.permissionOnboardingCompleted)
            assertEquals(false, vm.firstLaunchPermissionSetupNeeded.value)
        } finally {
            firstController.pause().stop().destroy()
        }

        // Subsequent MainActivity launch should go straight to main HUD without reopening onboarding.
        val secondController = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN))
        val secondActivity = secondController.setup().get()
        val secondVm = ViewModelProvider(secondActivity)[JarvisViewModel::class.java]

        try {
            pumpUntil { secondVm.firstLaunchPermissionSetupNeeded.value == false }
            assertEquals(OverlayType.NONE, secondVm.activeOverlay.value)
            assertNull(
                "No automatic permission popup should fire after onboarding is completed",
                Shadows.shadowOf(secondActivity).lastRequestedPermission
            )
        } finally {
            secondController.pause().stop().destroy()
        }
    }

    @Test
    fun `permission helpers detect denied and granted permissions accurately without false positives`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        assertFalse(isRuntimePermissionGranted(app, Manifest.permission.RECORD_AUDIO))
        assertFalse(isNotificationPostPermissionGranted(app))
        assertFalse(isLocationPermissionGranted(app))
        assertFalse(isDndPolicyGranted(app))
        assertFalse(isDefaultAssistantHeld(app))

        val initialMissing = missingRuntimePermissionsForOnboarding(app)
        assertTrue(initialMissing.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(initialMissing.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(initialMissing.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertTrue(initialMissing.contains(Manifest.permission.READ_CALENDAR))
        assertTrue(initialMissing.contains(Manifest.permission.READ_CONTACTS))
        assertTrue(initialMissing.contains(Manifest.permission.CAMERA))

        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.READ_CALENDAR
        )

        assertTrue(isRuntimePermissionGranted(app, Manifest.permission.RECORD_AUDIO))
        assertTrue(isLocationPermissionGranted(app))
        assertFalse(isNotificationPostPermissionGranted(app))
        val afterGrantMissing = missingRuntimePermissionsForOnboarding(app)
        assertFalse(afterGrantMissing.contains(Manifest.permission.RECORD_AUDIO))
        assertFalse(afterGrantMissing.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertFalse(afterGrantMissing.contains(Manifest.permission.ACCESS_COARSE_LOCATION))
        assertFalse(afterGrantMissing.contains(Manifest.permission.READ_CALENDAR))
        assertTrue(afterGrantMissing.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(afterGrantMissing.contains(Manifest.permission.READ_CONTACTS))
        assertTrue(afterGrantMissing.contains(Manifest.permission.CAMERA))

        // Settings fallback assistant detection works when package matches assistant setting
        Settings.Secure.putString(app.contentResolver, "assistant", "${app.packageName}/.AssistantOverlayActivity")
        assertTrue(isDefaultAssistantHeld(app))
    }

    @Test
    @Config(sdk = [28])
    fun `android 9 skips POST_NOTIFICATIONS runtime prompt while checking core permissions`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(isNotificationPostPermissionGranted(app))
        val missing = missingRuntimePermissionsForOnboarding(app)
        assertFalse(missing.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(missing.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(missing.contains(Manifest.permission.READ_CONTACTS))
        assertTrue(missing.contains(Manifest.permission.CAMERA))
    }

    @Test
    fun `PermissionOnboardingSheet and SettingsSheet compose cleanly with updated flows`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val vm = ViewModelProvider(
            activity,
            JarvisViewModel.factory(activity.application)
        )[JarvisViewModel::class.java]

        try {
            activity.setContent {
                JarvisTheme(screenConfig = ScreenConfig()) {
                    PermissionOnboardingSheet(viewModel = vm, onClose = { vm.completePermissionOnboarding() })
                }
            }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            val beforeTick = vm.permissionRefreshTick.value
            vm.markPermissionsUpdated()
            assertTrue(vm.permissionRefreshTick.value > beforeTick)

            activity.setContent {
                JarvisTheme(screenConfig = ScreenConfig()) {
                    SettingsSheet(viewModel = vm, onClose = {})
                }
            }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
