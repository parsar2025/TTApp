# TTApp v2 Development Roadmap & Requirements Audit

> **Branch:** `feature/v2-time-tracker` | **Current Version:** `0.2.1` (`versionCode = 3`)  
> **DB Backups Preserved:** `.gradle/backups/2026-12-18-before-v2/ttapp-db-backup-2026-12-18-before-v2.tar` (v1) & `.gradle/backups/2026-12-18-after-v2/` (v2, 24 tasks / 55 sessions / 79 intervals verified).  
> **Offline Build Gate:** `0.2.1` (`app-debug.apk` + `app-debug-androidTest.apk`) compiled cleanly with zero Kotlin warnings; 12/12 JVM unit tests passed; `MIGRATION_1_2` + `MIGRATION_2_3` schemas validated.

---

## Complete Requirements Audit (All User Requests)

| # | Requirement | Status | Notes / Remaining Work |
| :-: | :--- | :--- | :--- |
| 1 | **Preserve DB with backup before any update** | Done | Verified SQLite backups pulled pre- and post-migration; non-destructive `MIGRATION_1_2` & `MIGRATION_2_3` with zero destructive fallback. |
| 2 | **Rename "Stopwatch" → "Time Tracker" across app** | Done | Renamed tab header (`TIME TRACKER`), bottom nav (`Time Tracker` / `Tracker (N)`), notification channel (`Live time tracker`), and tests. |
| 3 | **Job → Sessions hierarchy (Option A)** | Done | Top-level Job/Task (`Uni`, `Work`, `belief`) with child sessions underneath, each having its own timestamps & description. |
| 4 | **Per-session editable descriptions + fix save bug** | Done | 300ms debounced auto-save + flushes on Pause/Resume/Stop/Switch/Tab/`ON_STOP`. Completed sessions editable via tap on Home & History. |
| 5 | **Editable task/job titles (fix typos)** | Done | Inline expandable Rename Task field in `EditSessionDialog` and History header updates matching normalized rows cleanly. |
| 6 | **Manual time entry (From–To range OR X hours/mins)** | Done | `LogTimeDialog` supports `From – To` (including cross-midnight) and `Duration` (`Manual · HH:MM:SS`) with Shamsi + Gregorian dates. |
| 7 | **Eliminate `00:00` midnight slicing + configurable cutoff + manual day override** | Done | Hard `00:00` slice removed; configurable cutoff in Settings (default `01:00 AM`); 1-tap `← Prev day` / `Next day →` / date picker per session. |
| 8 | **Fix Home ordering (strictly descending: newest on top)** | Done | Days newest-first, running tasks pinned at top, task cards sorted descending by latest activity, sessions descending inside cards. |
| 9 | **Selective Duplicate Unify & Insights normalization** | Done | Insights normalizes across task cards & Daily/Monthly/Yearly views; Home `Review & Unify` banner & Settings open `UnifyDuplicatesDialog` with checkboxes (`All` / `None`). |
| 10 | **Grouped CSV export (date range + job filter + Shamsi)** | Done | `CsvExportDialog` in Insights with `Gregorian` / `Shamsi` / `Both` calendar modes, Start/End pickers, presets, multi-select job filters, UTF-8 BOM, per-session descriptions, and subtotals. |
| 11 | **Simultaneous multi-task timers + flip/slide switcher** | Done | `active_trackers` table lets multiple jobs run concurrently without stopping each other; horizontal chip strip + chevron buttons + swipe-to-flip animation. |
| 12 | **No-scroll Time Tracker tab & cleaner animated dialogs** | Done | Zero-scroll layout with side-by-side `Start/Pause` & `Stop`, single-row `Most used` chips, and unified `TTModalCard` dialogs with collapsible sections & smooth animations. |
| 13 | **4 Animated App Themes + Theme-matched notification** | Done | Added **Cyan**, **Ocean**, **Amber**, and **Violet** themes persisted in `app_settings.themeId` (`MIGRATION_2_3`); notification accent & chip color sync to the selected theme. |
| 14 | **Fix AOD / Now Bar not showing** | **Pending Device QA** | Removed `colorized = true` (which disqualifies Android 16+ Live Update promotion), kept non-null `shortCriticalText`, and granted `POST_PROMOTED_NOTIFICATIONS=allow`. Needs live verification with One UI `enable_notification_nowbar_test` once phone reconnects. |

---

## Phase Status

- **Phase A (Branding, Themes, Shamsi CSV, Selective Unify, Dialog Redesign & AOD Promotion Fix):** Complete.
- **Phase B (Offline JVM Tests, Migration Validation & `0.2.1` Debug + AndroidTest APK Builds):** Complete (12/12 JVM tests passing).
- **Phase C (Device Backup, `:app:connectedDebugAndroidTest`, `0.2.1` Install & Live AOD Check):** Ready — waiting for USB connection of Galaxy S23 Ultra (`SM_S918B`).
