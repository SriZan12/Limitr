# Release checklist

Repository readiness is not Play approval. This work does not upload or publish anything and does not claim the Console warning is cleared.

## Configure signing locally

Use the existing upload key registered for this app. Keep it outside Git and keep credentials on your machine or in your CI secret store. No keystore needs to be sent to a reviewer.

Create the gitignored root `keystore.properties` locally with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`. Use forward slashes for Windows paths. The properties file and common keystore extensions are gitignored. Alternatively set these environment variables in your shell/CI secret configuration; nonempty environment values take precedence over the file:

| Property | Environment variable |
|---|---|
| storeFile | LIMITR_KEYSTORE_FILE |
| storePassword | LIMITR_KEYSTORE_PASSWORD |
| keyAlias | LIMITR_KEY_ALIAS |
| keyPassword | LIMITR_KEY_PASSWORD |

Debug builds need no release credentials. Release packaging fails if credentials or the keystore file are missing; it never falls back to the debug key. Check configuration without packaging with `./gradlew :app:validateReleaseSigning` (`.\gradlew.bat` on Windows).

## Exact build commands

From the repository root with JDK 17+ and Android SDK 36 configured:

```powershell
# Signed AAB for Google Play
.\gradlew.bat :app:bundleRelease
# Signed APK for direct testing
.\gradlew.bat :app:assembleRelease
# Build, lint and unit-test gate
.\gradlew.bat :app:assembleDebug :app:lintDebug :app:lintRelease :app:testDebugUnitTest
```

On macOS/Linux use `./gradlew`. Outputs:

- AAB: `app/build/outputs/bundle/release/app-release.aab`
- APK: `app/build/outputs/apk/release/app-release.apk`
- R8 mapping: `app/build/outputs/mapping/release/mapping.txt` (retain with the release for crash deobfuscation).

R8 code shrinking/optimization/obfuscation and resource shrinking are enabled. The standard optimized Android rules and dependency consumer rules apply; no blanket keep-all or ignore-warnings rule is added.

For direct testing on a compatible test installation: `adb -s YOUR_TEST_DEVICE install -r app/build/outputs/apk/release/app-release.apk`. A locally upload-key-signed APK may have a different certificate from the Play-installed app. Use a fresh isolated test installation for that APK, and Play internal testing for upgrades using the actual Play app-signing lineage.

References: [Android signing](https://developer.android.com/studio/publish/app-signing) and [R8 configuration](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization). Validation performed with a disposable test key does not make those local artifacts suitable for Play upload.

## Before rollout

1. Confirm in Play Console that `com.khadka.Limitr` is the published listing and that proposed versionCode **14**, versionName **1.3.2**, exceeds every uploaded code (the branch previously used 13). The development `com.example.limitr` installation is a different Android sandbox; it cannot automatically transfer into the published app ID.
2. Obtain shipped database samples and the signed previous APK from the release owner. Back up test devices; perform an in-place signed upgrade using the same signing lineage. Check timers, intervals, old history, Crypto, notification preferences and local settings. Never clear app data to make an upgrade pass. Do not roll out while any known shipped schema lacks a tested migration. Unknown schemas deliberately retain data and pause enforcement.
3. Run `gradlew.bat assembleDebug testDebugUnitTest lintDebug`, then `gradlew.bat connectedDebugAndroidTest` with a booted test device and `gradlew.bat assembleRelease bundleRelease`. JDK 17+ and Android SDK 36 are required. This workspace used `-g .work/gradle` because the user's global Gradle registry was unwritable. Run emulator testing separately if host memory is constrained.
4. Inspect the release APK with SDK `aapt dump badging`: expected application ID `com.khadka.Limitr`, minSdk 23, targetSdk 36, versionCode 14. Run `python tools/check_native_alignment.py <apk-or-aab>` and `zipalign -c -P 16 -v 4 <apk>`. DataStore introduces a native library even though application code is Kotlin/XML. Static alignment checks do not replace execution on a 16 KB device.
5. Build the signed release AAB with the configuration above. Verify the APK with `apksigner verify --verbose <apk>`, the AAB with `jarsigner -verify <aab>` and `java -jar bundletool.jar validate --bundle=<aab>`. Verify certificate lineage against the previous release. Check bundle-generated APKs in Play internal testing.
6. Complete accessibility declaration/review in Play Console with `isAccessibilityTool=false`. Record an updated video demonstrating the disclosure, affirmative consent, manual settings grant, selected-app blocking, expiry/cancellation and disabling the service. Explain package-window events only, no screen contents, and voluntary consumer blocking. Remove requests/declarations for broad package visibility, exact alarms, overlay and storage access if they no longer apply. Notification access and usage access are optional features with separate disclosures.
7. Update the store listing, privacy policy and Data Safety answers to match offline operation and Firebase removal. Keep an owner-accessible process for deletion of historic Firebase accounts/profile data; removing the SDK does not delete that remote data. Verify no Firebase SDK/provider or obsolete permissions are in the final merged manifest. Review the backup/restore disclosures and re-consent on restored installations.
8. Execute the manual matrix in TESTING.md, especially minimum API 23, API 36, production upgrade, service revocation/restoration, alarm delays/Doze, reboot, force-stop, split screen/PiP, font scaling and larger displays. The app cannot guarantee continuous service execution or prevent bypasses.
9. Upload only after owner approval to an internal track, review pre-launch reports, then staged production rollout. Confirm the listing-specific submission deadline in Play Console. Publication and Google's confirmation, not the PR, determine compliance.
10. Monitor Play Android vitals (crashes/ANRs), reviews and permission-onboarding reports after each rollout stage. No new remote crash-reporting service was introduced. Collect opt-in redacted diagnostics; do not request screen contents, account tokens or detailed usage histories. Pause rollout for migration failures, blocking-window failures or unexplained data changes.


## Current candidate, 5 November 2026

Version **1.3.2 / code 14** adds bounded overlay recovery, contains window/resource failures and keeps the existing Accessibility settings button usable after a disconnection. See [diagnosis, exact validation and Redmi retest procedure](FIX_HYPEROS_SERVICE_RECOVERY.md). The reported Redmi termination cause still needs a device exit/crash record; this is not a claim that HyperOS restrictions have been bypassed.

The final `testDebugUnitTest assembleDebug assembleDebugAndroidTest lintDebug lintRelease assembleRelease bundleRelease` gate passed in **11m 10s**, with **94 unit tests**, zero lint errors and 64 existing warnings per variant. R8/resource shrinking, APK/AAB signatures, bundletool validation and static ZIP/native alignment pass. Both artifacts use the owner-confirmed upload certificate `C0:32:7A:8C:EA:EB:52:DA:24:00:BE:66:F4:86:2C:8B:E0:91:84:EC`.

The final warmed API 36 suite passed **22/22** cases; API 23 passed **12/12 supported** cases. Both crash buffers were empty. The signed release passes repeated landscape-game launches before/after a controlled process kill and stock Android's automatic rebind. A local same-key code 12 → 14 update retained Room timer/history rows and DataStore bytes. Initial device failures, test synchronization corrections and the limits of this synthetic upgrade are recorded in the linked report. Physical HyperOS and a Play-signed code-13 upgrade remain tester checks.

Stable local copies (gitignored):

- AAB: `.work/redmi-2026-11-05/Limitr-1.3.2-14.aab`; SHA-256 `21b0ca707d7c9024a3007b0b04fa5f0611014d1c8b2b25054411630cf2b9d7ff`.
- APK: `.work/redmi-2026-11-05/Limitr-1.3.2-14.apk`; SHA-256 `50b4cc0f746730d020b0c3a34a2c9db1b4b33394c45bad4976fbcb138c93cd33`.
- R8 mapping and verification logs are alongside these files. Use Play internal testing for a Play-signed upgrade on the affected phone. Nothing was uploaded or published by this task.

## Previous candidate, 3 November 2026

Version **1.3.1 / code 13**, target SDK 36, includes the [launch-detection fix](FIX_APP_LAUNCH_DETECTION.md). The only application-source change since that fix is the version bump. UI, permission flow and Room schema are unchanged.

Built and checked with JDK 21:

```powershell
.\gradlew.bat -g .work/gradle --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8' '-Pkotlin.compiler.execution.strategy=in-process' testDebugUnitTest lintDebug lintRelease bundleRelease --console=plain
```

- Build passed in 11m 2s; all 80 unit tests passed. Debug and release lint each have zero errors and 64 existing warnings.
- R8/resource shrinking enabled; AAB signature, bundletool validation and static native alignment passed. The manifest confirms `com.khadka.Limitr`, version 13 / 1.3.1, min SDK 23 and target SDK 36. All 384 compiled XML resources match the previously verified blocking-fix bundle.
- Upload certificate SHA-1: `C0:32:7A:8C:EA:EB:52:DA:24:00:BE:66:F4:86:2C:8B:E0:91:84:EC`, matching the replacement key the owner confirmed Play accepted.
- Stable local AAB: `.work/release-1.3.1-13/Limitr-1.3.1-13.aab` (3,750,915 bytes). SHA-256: `43c2721efe678b4de4754dc84cd9c51f69306702cca45d47882b5dc8dcec0846`. Its R8 mapping is saved alongside it as `mapping.txt`; verification results and build logs are in the same gitignored directory.
- This packaging pass did not rerun device suites or upload to Play. The preceding fix passed 21 API 36 and 12 supported API 23 tests. Actual Redmi/Infinix game blocking and an upgrade from the published Play-signed app still require the manual checks in the linked fix report.

## Previous candidate, 29 October 2026

The owner confirmed that Play accepted the replacement upload key and selected versionCode 12 / versionName 1.3.0. Those historical [QA results](QA_2026_10_29.md) predate the [launch-detection fix](FIX_APP_LAUNCH_DETECTION.md) and the version 1.3.1 / code 13 candidate. Use the newly built `app/build/outputs/bundle/release/app-release.aab`; `app/release/app-release.aab` is a separate older local file.
