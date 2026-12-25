package com.khadka.limitr.utils

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import com.khadka.limitr.R
import com.khadka.limitr.blocking.BlockingDiagnostics
import com.khadka.limitr.blocking.BlockingSession

/** Owned exclusively by the accessibility service, without singleton/Activity references. */
class OverlayScreen {
    private var manager: WindowManager? = null
    private var view: View? = null
    private var revision: String? = null
    val isShowing get() = view != null

    fun show(service: AccessibilityService, session: BlockingSession, onHome: () -> Unit,
             onDetails: () -> Unit, onUnexpectedDetach: () -> Unit = {}): Boolean {
        if (revision == session.revision && view != null) return true
        removeOverlayView()
        // Home has already been requested. A framework/resource failure here must not take down
        // the accessibility service and leave every subsequent launch unenforced.
        return try {
            val candidate = LayoutInflater.from(service).inflate(R.layout.overlay, null)
            AcmeTypography.applyTree(candidate) // Service windows do not use AppCompat's inflater.
            candidate.findViewById<TextView>(R.id.appBlock).text = service.getString(R.string.app_is_blocked, session.appName)
            val icon = candidate.findViewById<ImageView>(R.id.appIcon)
            try { icon.setImageDrawable(ViewUtils.getAppIconByPackageName(service, session.packageName)) }
            catch (error: RuntimeException) {
                // An external icon is optional; the notice and its controls must still work.
                BlockingDiagnostics.failure("overlay_icon", error)
                icon.setImageResource(R.mipmap.ic_launcher)
            }
            candidate.findViewById<Button>(R.id.exit).setOnClickListener { onHome() }
            candidate.findViewById<Button>(R.id.goToActivityBlocked).setOnClickListener { onDetails() }
            val windowManager = service.getSystemService(WindowManager::class.java)
            val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 30) {
                    // The window background covers system bars; Insets.apply keeps controls clear.
                    setFitInsetsTypes(0)
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            Insets.apply(candidate)
            candidate.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    if (view !== v) return // Intentional removal clears ownership before detaching.
                    view = null
                    manager = null
                    revision = null
                    BlockingDiagnostics.state("overlay_detached_by_system")
                    onUnexpectedDetach()
                }
            })
            manager = windowManager
            view = candidate
            revision = session.revision
            windowManager.addView(candidate, params)
            BlockingDiagnostics.state("overlay_attached")
            true
        } catch (error: RuntimeException) {
            BlockingDiagnostics.failure("overlay_show", error)
            removeOverlayView() // Also releases any partially registered window.
            false
        }
    }

    fun remaining(millis: Long) { view?.findViewById<TextView>(R.id.remainingTime)?.text = DateAndTime.formatTimeInNumbers(millis) }
    fun removeOverlayView() {
        val old = view
        val oldManager = manager
        // Clear first: detach callbacks and failed removals must not retain a false showing state.
        view = null
        manager = null
        revision = null
        if (old != null) {
            try { oldManager?.removeViewImmediate(old) }
            catch (_: IllegalArgumentException) { /* The system already removed the window. */ }
            catch (error: RuntimeException) { BlockingDiagnostics.failure("overlay_remove", error) }
        }
    }
}
