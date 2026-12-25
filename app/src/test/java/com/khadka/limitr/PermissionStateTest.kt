package com.khadka.limitr

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.khadka.limitr.blocking.*
import com.khadka.limitr.services.blockerServices.AppLaunchDetector
import com.khadka.limitr.utils.Permissions
import com.khadka.limitr.utils.SessionText
import com.khadka.limitr.utils.PermissionSetupDialog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class PermissionStateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @Test fun nullNotificationSettingsDoNotCrash() {
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", null)
        assertFalse(Permissions.isNotificationServiceEnable(context))
    }
    @Test fun grantedButStoppedServiceCanReopenTheExistingSettingsRoute() {
        EnforcementStatus.accept(context)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(context, AppLaunchDetector::class.java).flattenToString())
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Limitr)
        controller.setup()
        val activity = controller.get()
        val setup = PermissionSetupDialog()
        try {
            EnforcementStatus.set(Enforcement.DISCONNECTED)
            setup.showNow(activity.supportFragmentManager, PermissionSetupDialog.TAG)
            val button = setup.requireView().findViewById<Button>(R.id.grantAccessiblePerm)
            assertTrue("An existing grant must not disable recovery for a stopped service", button.isEnabled)
            button.performClick()
            assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(activity).nextStartedActivity.action)
            EnforcementStatus.set(Enforcement.WINDOW_UNAVAILABLE)
            setup.onResume()
            assertTrue(button.isEnabled)
            EnforcementStatus.set(Enforcement.CONNECTED)
            setup.onResume()
            assertFalse("Healthy grant state keeps the existing setup behaviour", button.isEnabled)
        } finally {
            setup.dismissNow()
            controller.pause().stop().destroy()
            EnforcementStatus.set(Enforcement.DISCONNECTED)
        }
    }
    @Test fun savedSessionsAreNotPresentedAsOperationalWithoutConsentOrConnection() {
        val state = SessionState(loaded = true)
        assertTrue(SessionText.availability(context, state).contains("disclosure"))
        EnforcementStatus.accept(context)
        assertTrue(SessionText.availability(context, state).contains("unavailable"))
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(context, AppLaunchDetector::class.java).flattenToString())
        EnforcementStatus.set(Enforcement.DISCONNECTED)
        assertTrue(SessionText.availability(context, state).contains("disconnected"))
        EnforcementStatus.set(Enforcement.WAITING_FOR_APP)
        assertTrue(SessionText.availability(context, state).contains("waiting"))
        EnforcementStatus.set(Enforcement.CONNECTED)
        assertTrue(SessionText.availability(context, state).contains("service connected"))
        assertTrue(SessionText.availability(context, state.copy(error = true)).contains("paused"))
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        assertTrue(SessionText.availability(context, state).contains("unavailable"))
    }
}
