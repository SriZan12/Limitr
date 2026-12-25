package com.khadka.limitr

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.khadka.limitr.blocking.*
import com.khadka.limitr.data.local.appdatabase.LimitrDatabase
import com.khadka.limitr.services.blockerServices.AppLaunchDetector
import com.khadka.limitr.utils.OverlayScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** The real event/reconcile code, with only Room's already-loaded snapshot and WindowManager controlled. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AppLaunchRecoveryTest {
    @Test fun transientWindowFailureRetriesWithoutAnotherLaunchOrAnotherHomeAction() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            assertEquals(1, attempts)
            assertEquals(Enforcement.WINDOW_UNAVAILABLE, EnforcementStatus.state.value)
            failWindow = false
            advanceTimeBy(2_000); runCurrent()
            assertTrue("A transient failure must recover without another app event", overlay.isShowing)
            assertEquals(2, attempts)
            assertEquals(1, shadowOf(service).globalActionsPerformed.count { it == AccessibilityService.GLOBAL_ACTION_HOME })
        }
    }

    @Test fun persistentWindowFailureHasABoundedRetryBudget() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            advanceTimeBy(10_000); runCurrent()
            assertEquals("Initial attempt plus three retries, never a tight/infinite loop", 4, attempts)
            assertFalse(overlay.isShowing)
            assertEquals(Enforcement.WINDOW_UNAVAILABLE, EnforcementStatus.state.value)
        }
    }

    @Test fun queuedOwnWindowEventCannotCancelPendingRecovery() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            event(service.packageName)
            failWindow = false
            advanceTimeBy(2_000); runCurrent()
            assertTrue("A queued overlay event is not a return to a LIMITR Activity", overlay.isShowing)
            assertEquals(2, attempts)
        }
    }

    @Test fun duplicateEventsCannotReplayHomeOrRestartTheRetryBudget() = runTest {
        withDetector {
            failWindow = true
            repeat(20) { event("example.game") }
            advanceTimeBy(10_000); runCurrent()
            assertEquals(4, attempts)
            assertEquals(1, shadowOf(service).globalActionsPerformed.count { it == AccessibilityService.GLOBAL_ACTION_HOME })
            assertFalse(overlay.isShowing)
        }
    }

    @Test fun openingSettingsCancelsThePendingNotice() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            event("com.android.settings")
            failWindow = false
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, attempts)
            assertFalse(overlay.isShowing)
        }
    }

    @Test fun expiryWhileWaitingDoesNotShowAStaleBlock() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            snapshot.value = SessionState(loaded = true)
            failWindow = false
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, attempts)
            assertFalse(overlay.isShowing)
        }
    }

    @Test fun revokedConsentCancelsRecovery() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            service.getSharedPreferences("accessibility_consent", Context.MODE_PRIVATE).edit().clear().commit()
            failWindow = false
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, attempts)
            assertFalse(overlay.isShowing)
        }
    }

    @Test fun interruptCancelsRecoveryAndSubsequentLaunchStillBlocks() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            service.onInterrupt()
            failWindow = false
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, attempts)
            assertFalse(overlay.isShowing)
            event("example.game")
            assertTrue(overlay.isShowing)
        }
    }

    @Test fun screenOffCancelsPendingRecovery() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            ReflectionHelpers.getField<BroadcastReceiver>(service, "screenReceiver")
                .onReceive(service, Intent(Intent.ACTION_SCREEN_OFF))
            failWindow = false
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, attempts)
            assertFalse(overlay.isShowing)
        }
    }

    @Test fun destructionCancelsPendingRecovery() = runTest {
        withDetector {
            failWindow = true
            event("example.game")
            ReflectionHelpers.setField(service, "connected", false)
            service.onDestroy()
            failWindow = false
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, attempts)
            assertFalse(overlay.isShowing)
        }
    }

    private fun TestScope.withDetector(check: Harness.() -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, LimitrDatabase::class.java).build()
        // Do not call Hilt onCreate: this event-level test supplies its dependencies explicitly.
        // Binding/unbinding against the real system remains covered by device tests.
        val service = Robolectric.buildService(AppLaunchDetector::class.java).get()
        service.setTheme(R.style.Theme_Limitr)
        val clock = SessionClock(context)
        service.clock = clock
        service.coordinator = SessionCoordinator(context,
            SessionRepository(database, clock, context.getSharedPreferences("recovery", Context.MODE_PRIVATE)), clock)
        val snapshot = ReflectionHelpers.getField<MutableStateFlow<SessionState>>(service.coordinator, "mutableState")
        val now = clock.now()
        snapshot.value = SessionState(listOf(BlockingSession("example.game", "Game", "revision", "timer",
            now.wall, now.wall + 60_000, now.elapsed, 60_000, now.bootId)), loaded = true)
        ReflectionHelpers.setField(service, "connected", true)
        EnforcementStatus.accept(service)
        shadowOf(service.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "example.home"; name = "Launcher" } })
        val harness = Harness(service, snapshot)
        try { harness.check() }
        finally {
            // No real receiver was registered by this event-level fixture.
            ReflectionHelpers.setField(service, "connected", false)
            service.onDestroy()
            database.close()
            Dispatchers.resetMain()
        }
    }

    private class Harness(val service: AppLaunchDetector, val snapshot: MutableStateFlow<SessionState>) {
        var failWindow = false
        var attempts = 0
        val overlay = ReflectionHelpers.getField<OverlayScreen>(service, "overlay")
        init {
            val original = service.getSystemService(WindowManager::class.java)
            val windows = Proxy.newProxyInstance(WindowManager::class.java.classLoader,
                arrayOf(WindowManager::class.java)) { _, method, args ->
                if (method.name == "addView") {
                    attempts++
                    if (failWindow) throw WindowManager.BadTokenException("Temporary unavailable accessibility token")
                }
                try { method.invoke(original, *(args ?: emptyArray())) }
                catch (failure: InvocationTargetException) { throw failure.targetException }
            } as WindowManager
            ReflectionHelpers.setField(service, "mWindowManager", windows)
        }
        fun event(target: String) {
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
                packageName = target
                className = "FixtureActivity"
            }
            try { service.onAccessibilityEvent(event) } finally { event.recycle() }
        }
    }
}
