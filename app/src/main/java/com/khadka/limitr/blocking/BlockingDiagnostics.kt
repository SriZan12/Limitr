package com.khadka.limitr.blocking

import android.app.ActivityManager
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Log
import com.khadka.limitr.BuildConfig

/** Local system log only. Never record app names, event contents, exception messages or user data. */
@SuppressLint("LogNotTimber") // Timber's tree is debug-only; keep these bounded, sanitized release diagnostics.
object BlockingDiagnostics {
    private const val TAG = "LimitrBlocking"

    fun state(event: String) { Log.i(TAG, event) }
    fun failure(operation: String, error: RuntimeException) {
        Log.w(TAG, "$operation failed: ${error.javaClass.name}")
    }

    /** Called on IO from the service's lifecycle scope; Android owns the finite exit history. */
    fun previousExit(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val exit = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return
            state("previous_exit reason=${exit.reason} status=${exit.status} timestamp=${exit.timestamp} " +
                "pss_kb=${exit.pss} current_version=${BuildConfig.VERSION_CODE}")
        } catch (error: RuntimeException) { failure("exit_history", error) }
    }
}
