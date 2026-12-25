package com.khadka.limitr

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.khadka.limitr.blocking.BlockingSession
import com.khadka.limitr.utils.OverlayScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Faults at the Android/OEM boundary must not terminate all future blocking. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], shadows = [FailingIconPackageManager::class])
class OverlayRecoveryTest {
    private lateinit var service: OverlayHarnessService
    private lateinit var overlay: OverlayScreen
    private lateinit var session: BlockingSession
    private var attachFailure: RuntimeException? = null
    private var detachFailure: RuntimeException? = null
    private var attachments = 0

    @Before fun setUp() {
        FailingIconPackageManager.failure = null
        service = Robolectric.setupService(OverlayHarnessService::class.java)
        service.setTheme(R.style.Theme_Limitr)
        val original = service.getSystemService(WindowManager::class.java)
        service.windows = Proxy.newProxyInstance(WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java)) { _, method, args ->
            if (method.name == "addView") {
                attachments++
                attachFailure?.let { throw it }
            }
            if (method.name == "removeViewImmediate") detachFailure?.let { throw it }
            try { method.invoke(original, *(args ?: emptyArray())) }
            catch (failure: InvocationTargetException) { throw failure.targetException }
        } as WindowManager
        overlay = OverlayScreen()
        session = BlockingSession(service.packageName, "Game fixture", "revision", "timer",
            1, 60_001, 1, 60_000, "boot")
    }

    @After fun tearDown() {
        attachFailure = null
        detachFailure = null
        FailingIconPackageManager.failure = null
        overlay.removeOverlayView()
        service.onDestroy()
    }

    @Test fun disappearingDisplayDoesNotCrashAndNextAttachmentCanSucceed() {
        attachFailure = WindowManager.InvalidDisplayException("Display removed during transition")
        assertFalse(overlay.show(service, session, {}, {}))
        assertFalse(overlay.isShowing)
        attachFailure = null
        assertTrue(overlay.show(service, session, {}, {}))
        assertTrue(overlay.isShowing)
        assertEquals(2, attachments)
    }

    @Test fun brokenExternalIconDoesNotPreventBlockingNotice() {
        FailingIconPackageManager.failure = Resources.NotFoundException("External icon unavailable")
        assertTrue(overlay.show(service, session, {}, {}))
        assertTrue(overlay.isShowing)
        assertEquals(1, attachments)
    }

    @Test fun revokedWindowAccessDoesNotRetainAStaleShowingState() {
        assertTrue(overlay.show(service, session, {}, {}))
        detachFailure = SecurityException("Window access revoked")
        overlay.removeOverlayView()
        assertFalse(overlay.isShowing)
    }
}

class OverlayHarnessService : AccessibilityService() {
    var windows: WindowManager? = null
    override fun getSystemService(name: String): Any? =
        if (name == Context.WINDOW_SERVICE && windows != null) windows else super.getSystemService(name)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class FailingIconPackageManager : ShadowApplicationPackageManager() {
    companion object { var failure: RuntimeException? = null }
    @Implementation override fun getApplicationIcon(packageName: String): Drawable {
        failure?.let { throw it }
        return super.getApplicationIcon(packageName)
    }
}
