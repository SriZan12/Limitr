# App launch detection investigation, 3 November 2026

## Finding and minimal fix

The current branch already targets API 36. The exact APK/version and Redmi/Infinix models used in the report were not available, and no affected phone was connected. This investigation confirms and fixes a reproducible failure in this branch; it does not claim that the same failure is the sole cause on those phones.

The service configuration could lose a launch **before `onAccessibilityEvent` was called**:

1. `notificationTimeout="100"` makes Android retain one pending event per event type, not per package. A second package's window event can replace the blocked app's pending window event. This is Android's actual dispatch implementation, not merely a 100 ms delivery delay.
2. Without `flagIncludeNotImportantViews`, Android excludes events associated with views it classifies as unimportant for accessibility. A custom-rendered/full-screen app can therefore lose its starting-window event to coalescing and have its subsequent view event filtered out as well.

The API 36 reproduction used a full-screen `SurfaceView` fixture whose decor is marked `IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS`. A separate observer injected a second package's window event immediately after observing the fixture's launch. The unmodified app failed with **“External app launch was not blocked; status=CONNECTED.”** The trace contained the fixture's starting window, the other package's transient event, then the game Activity events. The block was saved through the real Room repository; the service was connected and no app crash was recorded. A simple game-surface test alone was not a dependable reproduction; the controlled intervening event established the dispatch failure.

Production changes are only two settings in `accessibility_service_config.xml`:

- Set `notificationTimeout` to **0**, preserving each window-state event instead of discarding earlier packages' events in the system queue.
- Add **`flagIncludeNotImportantViews`**, so window-state events from custom-rendered views reach the detector.

Only `TYPE_WINDOW_STATE_CHANGED` is subscribed. Existing duplicate-window handling remains in the detector. `canRetrieveWindowContent=false`, `isAccessibilityTool=false`, all permissions, UI, consent/setup flow, Room schema and blocking behavior are unchanged. The on-device tests explicitly verify the service still has **zero screen-content capabilities**. This does not enable reading view trees or screen text, add UsageStats polling, keepalive jobs, a foreground service, or OEM-specific settings launches.

## Checks requested in the bug report

| Area | Finding / action |
|---|---|
| Lifecycle | `onServiceConnected` reloads Room state and collects changes; `onInterrupt` clears the notice and waits for another event; unbind/destroy remove windows, callbacks and collectors. Reconnect and subsequent blocking are covered by the device test. No lifecycle rewrite was justified by this reproduction. An enabled Settings toggle does not prove the service is currently bound. |
| Event configuration/filtering | Confirmed the two delivery filters above. No manifest package allowlist exists. The essential-app exclusions cover LIMITR, Home, Settings, phone/emergency, keyboard and system components; they do not explicitly exclude the reported games or Instagram. |
| Android 16 / target 36 | Reviewed the all-app and target-36 behavior changes. The announcement deprecation is unrelated to the subscribed window-state events. JobScheduler changes do not govern this bound service's launch callback. No API 36 background-Activity workaround is required for automatic enforcement. |
| OEM game/battery restrictions | Xiaomi documents Game Turbo background-memory cleanup and an app memory whitelist, plus background-autostart controls. These can be a separate failure mode, but device state/logs are needed to establish it. The Infinix model/firmware is unknown. No app code can promise to reverse an OEM force-stop or restart a service Android will not bind. |
| Blocking method | The service requests `GLOBAL_ACTION_HOME` and attaches `TYPE_ACCESSIBILITY_OVERLAY`. It does not automatically start a blocking Activity and does not use `TYPE_APPLICATION_OVERLAY` / `SYSTEM_ALERT_WINDOW`. Details starts only after a tap. Home, full-display overlay, Settings access, Exit and expiry remain tested. |
| Room / threading | Suspend DAO queries and transactions load a coordinator `StateFlow`. Each accessibility callback checks that in-memory snapshot; it does not query Room synchronously. A launch observed during loading is retained for reconciliation when state arrives. Storage failures remain explicit; no entity, DAO or migration change was needed. |

## Validation

Final build gate: **PASS, 5m**. **80 unit tests pass**, with zero failures/errors/skips. Debug and release lint each report **0 errors and the same 64 existing warnings**. **API 36: 21/21 tests pass (128.01s). API 23: 12/12 supported tests pass (38.418s)**; nine newer-API tests are excluded on API 23. Both emulator crash buffers are empty. Earlier results in `QA_2026_10_29.md` describe the earlier artifact.

Signed R8 APK/AAB builds, APK/JAR signatures, bundletool validation and static ZIP/native 16 KB alignment pass. Decoding the actual optimized APK's service XML confirms event mask `0x20`, flags `0x2`, timeout `0`, `canRetrieveWindowContent=false` and `isAccessibilityTool=false`. Both DEX files are byte-for-byte identical to the previous release-smoke-tested build: the production change is configuration, not Kotlin bytecode. This pass exercised the new configuration with debug instrumentation and inspected release packaging; it does not claim a new full release UI smoke or a Play upload.

The signed testing APK is `.work/blocking-2026-11-03/release/Limitr-window-events-fix.apk` (SHA-256 `df5c950b5953e3320ed3c962fba4e3ceb75498caa69c5ee7f44f0764102756e5`). It uses the previously accepted upload certificate, SHA-1 `C0:32:7A:8C:EA:EB:52:DA:24:00:BE:66:F4:86:2C:8B:E0:91:84:EC`. The same folder retains the AAB, mapping and hash manifest. A Play-installed app may use a different app-signing certificate; use a compatible test installation or a higher-version internal-track release rather than uninstalling production data to bypass a signature mismatch.

The expanded accessibility tests cover a normal text Activity, a full-screen custom-rendered Activity, and an intervening package event for each. The event observer runs with `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`, stores only bounded test metadata, and restores its configuration afterward. Each scenario also checks a subsequent Activity launch, returning to LIMITR, Settings, Exit, service disconnect/reconnect and expiry. The Settings step waits for the prior Home transition to settle before starting a new user action; an intermediate test raced pending Home/window callbacks and was corrected rather than changing production navigation.

Commands (JDK 21, isolated emulators):

```powershell
.\gradlew.bat -g .work/gradle --max-workers=1 `
  '-Dorg.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8' `
  '-Pkotlin.compiler.execution.strategy=in-process' `
  testDebugUnitTest assembleDebug lintDebug lintRelease assembleRelease bundleRelease assembleDebugAndroidTest --console=plain

adb -s emulator-5560 shell am instrument -w -r `
  -e accessibilityChecks true -e notificationChecks true -e usageChecks true `
  com.khadka.Limitr.test/androidx.test.runner.AndroidJUnitRunner
```

Evidence is kept locally under `.work/blocking-2026-11-03/`. The older emulator snapshot was incompatible with the current emulator and cold-booted; the isolated prior QA installations were backed up before switching signing variants. Both emulators were stopped after testing. No personal phone or production data was modified. Existing local UI, manifest-formatting, SessionClock, IDE and signing-template changes remain separate.

## Device retest and remaining uncertainty

- [ ] Install the fixed candidate on a compatible test installation, retaining data. Toggle the existing LIMITR accessibility setting off/on once so the OEM reloads its configuration. Confirm a saved block remains active.
- [ ] Test Free Fire, PUBG, eFootball and Instagram individually, then game → Home → Instagram. Verify Home occurs before the notice, the status bar is covered and the countdown advances. Test launching a second Activity or returning from Recents.
- [ ] Open LIMITR and Android Settings, then reopen the blocked app. Check Exit, timer expiry, interval start/end, notification suppression and Crypto unblock. The patch must not make system settings inaccessible.
- [ ] Compare with the phone's game mode enabled/disabled. On Xiaomi, inspect Game Turbo's memory whitelist and background-autostart/battery restrictions if the service disappears. Record the exact model, Android/firmware build and installed LIMITR version before attributing the issue to an OEM.
- [ ] Test an in-place Play upgrade with existing Room data before production rollout. Version 1.3.0/code 12 is unchanged for this diagnostic build; publishing another update requires an unused versionCode.

If the phone still fails, capture these read-only diagnostics immediately after failure, before toggling accessibility or restarting LIMITR. They distinguish installed/enabled/bound/crashed state and process-exit reasons. Do not clear app data to troubleshoot.

```powershell
adb -s YOUR_DEVICE shell dumpsys accessibility > accessibility.txt
adb -s YOUR_DEVICE shell dumpsys activity exit-info com.khadka.Limitr > limitr-exits.txt
adb -s YOUR_DEVICE shell dumpsys package com.khadka.Limitr > limitr-package.txt
adb -s YOUR_DEVICE logcat -b crash -d > crashes.txt
```

System diagnostics may include other installed package names; review/redact unrelated entries before sharing. A disconnected or OEM-killed service is a different result from this connected-service event-delivery reproduction. Physical phones, the four named store apps, and OEM game modes were not exercised locally.

## Primary references

- [Android service flags and event timeout](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo): inclusion of otherwise unimportant view events and notification timeout semantics.
- [Android 16 event dispatch source](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/accessibility/java/com/android/server/accessibility/AbstractAccessibilityServiceConnection.java): `notifyAccessibilityEvent` replaces pending entries by event type; `clientWantsEventLocked` applies view-importance filtering.
- [Accessibility service lifecycle](https://developer.android.com/guide/topics/ui/accessibility/views/service) and [accessibility overlay window type](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY).
- [Android 16: all apps](https://developer.android.com/about/versions/16/behavior-changes-all) and [target-36 changes](https://developer.android.com/about/versions/16/behavior-changes-16); [background Activity security](https://developer.android.com/guide/components/activities/secure-bal).
- [Xiaomi Game Turbo memory whitelist](https://www.mi.com/my/support/article/KA-03436/) and [Xiaomi background autostart](https://www.mi.com/uk/support/faq/details/KA-507611/). The example model's menu paths are not a claim about the unidentified test phone.
