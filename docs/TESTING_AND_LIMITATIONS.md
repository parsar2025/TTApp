# Testing, Build Setup & Platform Limitations

## Validation snapshot

The debug APK built with Android SDK 36 and a full JDK 21. APK Signature Scheme v2 verification passed. The APK installed and the stopwatch screen opened on Samsung model SM-S918B running Android 17. All seven JVM tests passed, including local midnight and daylight-saving boundaries. Eight instrumentation tests passed on the same phone, including a stopwatch screen test. Android lint passed with warnings.

## API 36 release rehearsal

The release APK and unsigned AAB built successfully. Bundletool validated the AAB and reported `PAGE_ALIGNMENT_16K`. APK ZIP alignment and 64-bit native ELF segment alignment passed. The Samsung reported a 4 KB page size, so these checks do not cover runtime behavior on a 16 KB device. Debug and release JVM suites each passed seven tests. Android lint passed for both variants with warnings. Eight tests passed on Android 17 using a separate QA install.

On the Samsung, the QA stopwatch recovered after a real process force-stop and a physical reboot. After stopping, the saved task total was unchanged after another force-stop and launch. Pause, Resume, and Stop worked in the notification shade. Start and Stop also worked with notification permission denied.

Remaining device checks include 16 KB runtime, Samsung launcher widget sizing and actions, lock-screen/AOD behavior, and the extended battery profile. The release AAB requires upload signing before a Play submission.

## Build steps (Windows)

Prerequisites: JDK 17+, Android SDK Platform 36, Android Build Tools 36.0.0 and connectivity to Gradle/Google Maven repositories. Review and accept the Android SDK licenses yourself through Android Studio > SDK Manager (or supported command-line tooling).

```powershell
cd C:\Users\ASUS\Documents\Code\TTApp
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\gradlew.bat --version
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```

The signed debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. Run `gradlew.bat :app:connectedDebugAndroidTest` with an authorized USB device to repeat the repository and backup tests.

## Functional acceptance matrix

| Scenario | Expected behavior | Validation |
| --- | --- | --- |
| Start → close app → reopen | Recover task and correct elapsed time without background tick | Database reopen and screen recovery of a running task passed on device |
| Start → Pause → Resume → Stop | Correct interval records; no paused time added | Exact intervals and pause exclusion passed on device; Check Time and Stop passed through the UI |
| Return to stopped task | New session, lifetime total accumulates | Passed on-device repository test |
| Start task B while A runs | A's active interval closes; only B accumulates | Passed on-device repository test |
| Process killed | Tracking anchor persisted | Passed real force-stop on Samsung QA build |
| Reboot | Recover with documented wall-clock fallback | Simulated boot change and physical Samsung reboot passed |
| Clock/timezone edit | Monotonic duration within boot, consistent date grouping | Pending |
| Crossing midnight | Duration assigned across relevant local days | Passed JVM tests for midnight and DST |
| Edit/delete intervals | Totals update from saved interval records | Pending |
| Search titles/descriptions/tags | Relevant task rows returned | Pending |
| JSON backup/restore | Consistent data, protected replacement, paused restored session | Passed active-session export and paused restore on device |
| CSV export | Rows preserve task, session and interval data | Pending |
| Widget / notification actions | Buttons apply repository operations, UI refreshes on events | Notification shade Pause/Resume/Stop passed; widget and lock screen pending |
| Notification permission denied | Core stopwatch still works | Start and Stop passed on Samsung QA build |
| Large history and battery | Acceptable responsiveness, no periodic CPU wakeups | Pending profile |

JVM tests cover time arithmetic and local date boundaries. On-device tests use isolated databases and a controlled clock. They cover exact interval timestamps, paused time exclusion, repeated actions, independent session and task totals, task switching, database reopen, simulated reboot, wall-clock changes, and active-session backup and restore. The stopwatch screen test opens a running task, checks its displayed duration, and verifies that Stop saves the same duration.

## Android and Samsung One UI restrictions

- Third-party applications cannot assume public APIs for editing Samsung's **native Always-On Display**. TTApp source does not implement direct interactive AOD elements.
- Running sessions request Android Live Update promotion. The Galaxy S23 promoted the notification in testing. One UI controls the resulting lock-screen and AOD presentation, including which activity gets the Now Bar slot. A dedicated TTApp Now Bar card was not confirmed on AOD.
- Android 13+ notification permission is required for optional notifications. Denial must not stop normal task recording.
- Check Time updates the existing tracking notification and restores its normal status after three seconds. Both updates were verified under the same notification ID on the Galaxy S23.
- Widget dimensions, action delivery, launch restrictions, and battery optimization behavior need actual device testing.
- Do not use a battery-intensive full-screen AOD overlay to approximate missing native behavior.

## Timekeeping limitations

The monotonic elapsed-time clock is reliable for time intervals in a single boot, including screen-off operation. It resets on reboot; wall-clock fallback cannot distinguish powered-off time and may be wrong if device time changed. Cross-midnight accounting uses locally calculated calendar boundaries, so timezone transitions must be tested. A corrected history entry is an explicit user override.

## Data & privacy

- All core data is stored on device; app automatic cloud backup is disabled.
- CSV and JSON files become accessible wherever the user saves them with Android's document picker; treat them as personal activity records.
- Restore **replaces** the existing database's tasks and tracking data, so export a fresh backup first.
- Restore replaces records in one Room transaction. An active-session snapshot restored as paused on device. Malformed backups still need dedicated tests.
- Room schema v1 has no published migration path yet; never enable destructive fallback as a shortcut for release.

## Release definition

Only call an APK **working** after `assembleDebug` succeeds, `testDebugUnitTest` passes, critical user flows are exercised on a device, and errors or restrictions are accurately recorded. Only call the app **production-ready** after explicit device, accessibility, history/backup, and battery/performance sign-off.
