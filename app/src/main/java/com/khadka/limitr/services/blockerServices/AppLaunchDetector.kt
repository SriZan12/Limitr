package com.khadka.limitr.services.blockerServices

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.khadka.limitr.blocking.*
import com.khadka.limitr.ui.blocker.activity.BlockAppActivity
import com.khadka.limitr.utils.OverlayScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import javax.inject.Inject

@AndroidEntryPoint
class AppLaunchDetector : AccessibilityService() {
    @Inject lateinit var coordinator: SessionCoordinator
    @Inject lateinit var clock: SessionClock
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val overlay = OverlayScreen()
    private var renderJob: Job? = null
    private var stateJob: Job? = null
    private var windowRetryJob: Job? = null
    private var windowRetryCount = 0
    private var windowRetryRevision: String? = null
    private var foreground: String? = null
    private var foregroundWindow: Int? = null
    private var foregroundClass: String? = null
    // The blocked app is no longer foreground after Home; retain its session for the notice.
    private var blockedTarget: String? = null
    private var homePackage: String? = null
    private var essential = emptySet<String>()
    private var connected = false
    // Overlay events and our Activities share a package name. Activity callbacks distinguish a
    // real return to LIMITR without requesting access to other apps' window contents.
    private val ownActivities = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            foreground = packageName
            foregroundWindow = null
            foregroundClass = null
            clearNotice("own_activity_resumed")
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                foreground = null
                clearNotice("screen_off")
            } else scope.launch { coordinator.refresh(); reconcile() }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (connected) return
        connected = true
        application.registerActivityLifecycleCallbacks(ownActivities)
        essential = EssentialApps.packages(this)
        ContextCompat.registerReceiver(this, screenReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        EnforcementStatus.set(if (EnforcementStatus.consent(this)) Enforcement.WAITING_FOR_APP else Enforcement.NEEDS_CONSENT)
        BlockingDiagnostics.state("service_connected version=${com.khadka.limitr.BuildConfig.VERSION_CODE}")
        scope.launch(Dispatchers.IO) { BlockingDiagnostics.previousExit(applicationContext) }
        stateJob = scope.launch {
            // A system rebind can follow a suspended process or a delayed inexact alarm.
            coordinator.refresh()
            coordinator.state.collect { reconcile() }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected || event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (!EnforcementStatus.consent(this)) {
            EnforcementStatus.set(Enforcement.NEEDS_CONSENT)
            clearNotice("consent_unavailable")
            return
        }
        val target = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        // Overlay events can remain queued after detachment. Activity callbacks above identify
        // a real return to LIMITR; a queued window event must not cancel pending recovery.
        if (target == packageName && blockedTarget != null) return
        // A launch can open another Activity after Home was requested. Only suppress the same
        // window/class, not every event from that package, or that Activity can stay foreground.
        val windowClass = event.className?.toString()
        // Attachment recovery has its own bounded job; duplicates must not reset its budget.
        if (target == foreground && event.windowId == foregroundWindow && windowClass == foregroundClass) return
        foreground = target
        foregroundWindow = event.windowId
        foregroundClass = windowClass
        // Keep the notice over Home, but never over a newly opened app or system screen.
        if (target != homePackage) blockedTarget = null
        EnforcementStatus.set(Enforcement.CONNECTED)
        reconcile()
    }

    private fun reconcile() {
        renderJob?.cancel()
        renderJob = null
        val target = blockedTarget ?: foreground
        val state = coordinator.state.value
        val visible = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val session = if (visible && !state.error && EnforcementStatus.consent(this) && target !in essential)
            ScheduleEvaluator.activeFor(state.sessions, target, clock.now()) else null
        if (session == null) {
            clearNotice(when {
                !visible -> "screen_not_visible"
                state.error -> "storage_unavailable"
                !EnforcementStatus.consent(this) -> "consent_unavailable"
                target in essential -> "essential_app"
                else -> "no_active_rule"
            })
            return
        }
        if (blockedTarget == null || windowRetryRevision != session.revision) {
            resetWindowRetry()
            windowRetryRevision = session.revision
        }
        if (blockedTarget == null) {
            blockedTarget = session.packageName
            // Resolve the active launcher. Querying every Home handler also includes Settings'
            // boot fallback, which must never keep the notice over a real Settings screen.
            homePackage = try {
                packageManager.resolveActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName
            } catch (error: RuntimeException) {
                BlockingDiagnostics.failure("resolve_home", error)
                null
            }
            // Send the selected app to the background before attaching the blocking notice.
            // Do this once per launch, not on every countdown tick or Room publication.
            goHome()
        }
        val shown = overlay.show(this, session, onHome = {
            foreground = null
            clearNotice("exit_tapped")
            goHome()
        }, onDetails = {
            foreground = packageName
            clearNotice("details_tapped")
            // Direct response to a user tap, never an automatic background activity launch.
            try {
                startActivity(Intent(this, BlockAppActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("packageName", session.packageName))
            } catch (error: RuntimeException) { BlockingDiagnostics.failure("open_block_details", error) }
        }, onUnexpectedDetach = {
            renderJob?.cancel()
            EnforcementStatus.set(Enforcement.WINDOW_UNAVAILABLE)
            scheduleWindowRetry(session)
        })
        if (!shown) {
            EnforcementStatus.set(Enforcement.WINDOW_UNAVAILABLE)
            scheduleWindowRetry(session)
            return
        }
        windowRetryJob?.cancel()
        windowRetryJob = null
        EnforcementStatus.set(Enforcement.CONNECTED)
        renderJob = scope.launch {
            while (isActive) {
                val current = ScheduleEvaluator.evaluate(session, clock.now())
                if (current.phase != Phase.ACTIVE) {
                    // This is the render job itself: do not cancel it before refreshing expiry.
                    blockedTarget = null
                    resetWindowRetry()
                    BlockingDiagnostics.state("notice_cleared reason=expired")
                    overlay.removeOverlayView()
                    coordinator.refresh()
                    break
                }
                overlay.remaining(current.remaining)
                delay(minOf(1000L, current.remaining))
            }
        }
    }

    private fun goHome() {
        try {
            if (!performGlobalAction(GLOBAL_ACTION_HOME)) BlockingDiagnostics.state("home_action_unavailable")
        } catch (error: RuntimeException) { BlockingDiagnostics.failure("home_action", error) }
    }

    private fun scheduleWindowRetry(session: BlockingSession) {
        if (windowRetryJob?.isActive == true) return
        val delays = longArrayOf(200, 500, 1_000)
        if (windowRetryCount >= delays.size) {
            if (windowRetryCount == delays.size) {
                BlockingDiagnostics.state("overlay_retry_exhausted")
                windowRetryCount++
            }
            return
        }
        val wait = delays[windowRetryCount++]
        windowRetryJob = scope.launch {
            delay(wait)
            windowRetryJob = null
            // Reconcile rechecks visibility, consent, Room state and expiry. Never replay Home
            // merely because attachment failed, and never show a stale notice over Settings.
            if (connected && blockedTarget == session.packageName) reconcile()
        }
    }

    private fun resetWindowRetry() {
        windowRetryJob?.cancel()
        windowRetryJob = null
        windowRetryCount = 0
        windowRetryRevision = null
    }

    private fun clearNotice(reason: String) {
        if (blockedTarget != null || overlay.isShowing || windowRetryJob != null)
            BlockingDiagnostics.state("notice_cleared reason=$reason")
        blockedTarget = null
        renderJob?.cancel()
        renderJob = null
        resetWindowRetry()
        overlay.removeOverlayView()
    }

    override fun onInterrupt() {
        foreground = null
        clearNotice("interrupted")
        BlockingDiagnostics.state("service_feedback_interrupted")
        EnforcementStatus.set(Enforcement.WAITING_FOR_APP)
    }

    override fun onUnbind(intent: Intent?): Boolean { disconnect(); return super.onUnbind(intent) }
    override fun onDestroy() { disconnect(); scope.cancel(); super.onDestroy() }
    private fun disconnect() {
        if (connected) {
            connected = false
            try { unregisterReceiver(screenReceiver) }
            catch (error: IllegalArgumentException) { BlockingDiagnostics.failure("unregister_screen_receiver", error) }
            application.unregisterActivityLifecycleCallbacks(ownActivities)
            BlockingDiagnostics.state("service_disconnected")
        }
        stateJob?.cancel()
        stateJob = null
        clearNotice("disconnected")
        foreground = null
        foregroundWindow = null
        foregroundClass = null
        EnforcementStatus.set(Enforcement.DISCONNECTED)
    }
}
