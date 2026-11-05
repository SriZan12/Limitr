# Service/overlay recovery — 5 November 2026

## Report and what is established

The tester confirms version **1.3.1 / code 13** on a **Redmi 15 (25062RN2DA), Snapdragon 685, Android 16, HyperOS 3.0.304.0.WBOMIXM.C07**, security patch 2026-07-01. The first Mobile Legends launch was blocked without a visible notice; a later launch succeeded, and Android Accessibility settings said **“Not working.”** The phone is with another person and is not connected to this workspace. Game Turbo's state is unknown.

The first rejected launch is consistent with detection reaching the Home action. This is an inference, not a device trace. Unlike the previous connected-service event-delivery failure, the later unavailable service can indicate process death or loss of system binding. Android's [Settings source](https://android.googlesource.com/platform/packages/apps/Settings.git/+/8136e6d397032e6ce9c973a0998f0598303db24d/res/values/strings.xml) uses the stopped-service label when a service is enabled but not running; it does not by itself prove the user revoked permission. The screenshots show device specifications, not a crash reason. Neither an app crash nor HyperOS termination is established as the specific cause on this phone.

Confirmed code defects, reproduced against the old implementation with controlled framework failures:

1. Home is requested **before** preparing the overlay. Icon/resource loading and most window-operation exceptions escaped this path. Tests reproduced uncaught `Resources.NotFoundException`, `WindowManager.InvalidDisplayException` and removal-time `SecurityException`. An unhandled exception on this callback can terminate the app process and its accessibility service. These are injected failure cases, not claims that the Redmi emitted those exceptions. In particular, an invalid display is not assumed to occur on every ordinary rotation.
2. Even a caught temporary `BadTokenException` left the notice absent unless another event happened. The new recovery test failed before the patch because no second attachment occurred without another launch. The service could send Home successfully while presenting no notice.
3. Overlay ownership only tracked a stored View reference, without observing system detachment. An externally removed notice could still be considered present.
4. The existing permission dialog disabled its Accessibility button whenever the setting remained enabled. That prevented reopening the existing Settings route for a disconnected service. The new UI regression fails on the old implementation and verifies the existing button launches Android Accessibility settings after the fix.
5. Two event-handling regressions failed before correction: a queued own-overlay event cancelled a pending retry, and identical game events restarted the retry budget and repeated Home. Own Activity callbacks already distinguish real navigation; queued own events are now ignored while a notice is pending, and duplicate game events leave recovery to its bounded job.

## Fix

- Contain runtime exceptions at the overlay boundary, clean up partial attachments and keep the service available for future events. An unavailable external icon falls back to LIMITR's own icon; it cannot prevent the notice from appearing. Fatal VM errors are not swallowed.
- Retry an unavailable/detached window after 200 ms, 500 ms and 1 second, with a finite budget. Recheck current visibility, consent, saved rules and expiry. Do not repeat Home merely to retry the window. Cancel pending work on another foreground app, returning to LIMITR, screen-off, interruption, unbind/destroy or expiry.
- Observe unexpected window detachment, clear stale ownership and recover using the same bounded retry path. Intentional dismissal clears ownership first and does not re-show itself.
- Guard platform Home/details calls and clear service-owned callbacks/jobs during cleanup. Keep in-memory launch checks and the existing suspend Room reconciliation.
- Enable the existing Accessibility button when the service is disconnected or its window is unavailable, even if the grant remains present. Keep its existing label, consent screens and Settings destination; healthy connected states retain their previous behaviour.
- Keep bounded diagnostics in the local Android log under `LimitrBlocking`, including connection, attachment, dismissal reason, failure class and retry exhaustion. On API 30+, read the latest own-process exit metadata on IO in the service lifecycle scope. No target package names, screen/notification contents, exception messages or exit traces are logged by this helper. No network telemetry, extra permission or persisted usage history is added. Direct Android logging intentionally bypasses the debug-only Timber tree; its two lint warnings are narrowly suppressed with that reason.

**Version 1.3.2 / code 14.** No layout, font, navigation design, new permission/setup step, Room entity/schema, dependency, polling service or foreground service changes. UI-related fixes are limited to the existing Accessibility button becoming actionable for recovery and the existing icon slot using LIMITR's icon if the other app's icon cannot load. No automatic accessibility enablement, hidden settings changes or fake service restart is attempted.

## Validation

JDK 21, Gradle 8.13, SDK 36, one worker:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
.\gradlew.bat -g .work/gradle --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8' '-Pkotlin.compiler.execution.strategy=in-process' testDebugUnitTest assembleDebug assembleDebugAndroidTest lintDebug lintRelease assembleRelease bundleRelease
```

- Full gate passed in **11m 10s**: **94 unit tests**, no failures/errors/skips, debug/release lint **0 errors / 64 existing warnings each**. A later test-only synchronization change passed `assembleDebugAndroidTest lintDebug` in **1m 21s**, using a 1024 MB Gradle heap. Application artifacts did not change in that test-only pass.
- The three overlay fault tests, two initial retry tests, two queued/duplicate-event tests and stopped-service button test failed before their respective fixes. Coverage also checks bounded persistent failure, Settings navigation, expiry, consent revocation, interruption, screen-off and destruction.
- Signed R8/resource-shrunk APK/AAB pass signature verification, bundletool validation and static ZIP/native alignment. Certificate, hashes and build commands are in [RELEASE.md](RELEASE.md). All 384 compiled XML resources match the preceding blocking-fix bundle; this comparison does not claim identical application DEX.
- Initial device attempts failed and remain recorded. Host memory pressure produced a System UI ANR during cold boot. Tests also raced asynchronous service binding and unfinished Home/drawing transitions; the harness now waits for actual service membership, stable Home and a fresh rendered frame, retaining all original assertions. A later cold run passed 21/22 cases; its first notice was cleared with `screen_not_visible`, and it is not counted as a passing suite.
- Final warmed **API 36 suite: 22/22 pass in 145.174s**, crash buffer empty. All five accessibility scenarios exercise real system delivery and check Home, one full-display notice, countdown, returning to LIMITR/Settings, a second Activity, Exit, reconnect and expiry. The new landscape SurfaceView scenario removes the actual window through WindowManager and verifies recovery without another launch. The observer uses `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`; service screen-content capabilities remain zero.
- **API 23: 12/12 supported device tests pass in 37.343s**, crash buffer empty. Ten newer-API cases are excluded, not counted as passes. Both isolated emulators were stopped after validation; no physical phone or other project was modified.
- **Signed R8 API 36 smoke passes:** three landscape game launches before, and three after, a controlled SIGKILL. Each check finds Home resumed and exactly one surface-backed accessibility window. Screenshots confirm the full-display background and existing controls. Android rebound the service in a new process without toggling access; the release log recorded `previous_exit reason=2 status=9`. This was an intentional emulator kill, not evidence of the Redmi's exit reason or an OEM restart guarantee. The release crash buffer remained empty.
- A local same-upload-key **code 12 → 14** update preserved identical Room schema-14 timer/history records and DataStore bytes. The fixture used synthetic QA data and an older local signed build; it does **not** establish a code-13 Play-app-signing-lineage upgrade.
- The read-only diagnostics collector passed syntax/own-crash-filter fixtures (including rejection of unrecognized log headers) and ran successfully against the isolated API 36 emulator after the controlled kill. It captured the grant, binding and exit metadata without changing device settings.
- The original staged and unrelated unstaged user edits remain unchanged. Local builds include those existing workspace edits; they are excluded from this fix's commit. Logs, failed-before XML, R8 mapping and artifact copies are under gitignored `.work/redmi-2026-11-05/`.

After installing the debug application and test APK on an isolated device, both suites used:

```text
adb -s SERIAL shell am instrument -w -r -e accessibilityChecks true -e notificationChecks true -e usageChecks true com.khadka.Limitr.test/androidx.test.runner.AndroidJUnitRunner
```

## Device-specific limits and tester procedure

Xiaomi's [Redmi 15 FAQ](https://www.mi.com/global/support/faq/details/KA-592870/) identifies this Snapdragon 685 model, confirms Game Turbo support, and lists background app locking as unsupported. Therefore a generic “lock it in Recents” workaround is not assumed available. Xiaomi documents [Game Turbo memory cleanup and its memory whitelist](https://www.mi.com/my/support/article/KA-03436/) and [Memory exceptions](https://www.mi.com/my/support/article/KA-36416/). Those support a possible mechanism, not proof it killed LIMITR on the reported firmware.

Test the candidate on that Redmi before production rollout:

- [ ] Update through a compatible signing lineage, retaining Room timers/intervals, history, Crypto and notification preferences. Never uninstall the production app to bypass a certificate mismatch. An upload-key APK may differ from Play's app-signing certificate; use Play internal testing for that installation.
- [ ] Reconnect LIMITR using the existing Accessibility settings flow. Block Mobile Legends, launch it repeatedly from the launcher and Recents, and confirm Home, one full-display notice, countdown, Exit and expiry. Repeat game → Home → Instagram, and portrait/landscape transitions.
- [ ] Verify Settings and LIMITR remain usable, fresh onboarding opens Home without auth, and Crypto unblock/notification hiding still work.
- [ ] If it becomes “Not working,” capture diagnostics **before** restarting LIMITR or toggling accessibility. Then compare Game Turbo enabled/disabled and, if available on this firmware, add LIMITR to its Memory exceptions. Inspect Background autostart and battery restrictions for LIMITR; menu labels vary. Xiaomi's [background-autostart instructions](https://www.mi.com/uk/support/faq/details/KA-507611/) describe the general Settings → Apps → Permissions path, not a verified screenshot of this Redmi firmware.

On the tester's Windows computer with Android platform-tools and an authorized USB connection:

```powershell
.\tools\collect-blocking-diagnostics.ps1
# If more than one device is connected:
.\tools\collect-blocking-diagnostics.ps1 -Serial YOUR_DEVICE
# If adb is not on PATH/in the standard Android SDK location:
.\tools\collect-blocking-diagnostics.ps1 -AdbPath 'C:\platform-tools\adb.exe'
```

This script only reads the selected phone. It saves version/firmware, LIMITR's accessibility-setting membership, its service/exit records, the bounded blocking tag and crash entries identifying LIMITR. Other apps' crash entries are excluded. It does not launch/stop an app, toggle settings, collect screen/notification contents or upload anything. Review exception messages before sharing the resulting directory.

Interpret exit records by timestamp: Android distinguishes Java crash, native crash, ANR, memory pressure and other process exits. A `SIGKILL` alone is not proof of Game Turbo; some devices also report low-memory kills that way. An enabled setting alone does not prove an active binding. Android manages accessibility binding; the app cannot guarantee resurrection after OEM force-stop or programmatically restore a revoked grant.

## Primary Android references

- [Accessibility service lifecycle](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService): system-managed binding and interruption callbacks.
- [WindowManager.InvalidDisplayException](https://developer.android.com/reference/android/view/WindowManager.InvalidDisplayException) and [View attachment callbacks](https://developer.android.com/reference/android/view/View.OnAttachStateChangeListener).
- [ApplicationExitInfo](https://developer.android.com/reference/android/app/ApplicationExitInfo) and [own-process exit history](https://developer.android.com/reference/android/app/ActivityManager#getHistoricalProcessExitReasons(java.lang.String,%20int,%20int)): reason semantics, bounded history and low-memory/SIGKILL ambiguity.
