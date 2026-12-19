# TTApp — Offline-First Android Time Tracker & Local AI Coach

**A private, offline-first Android time tracker with simultaneous multi-timers, Shamsi/Gregorian analytics, and 100% on-device AI.**

TTApp records **when** work starts, pauses, resumes, and stops—not a stream of ticking seconds. Start one or more activities, put your phone away, return hours later, and check elapsed time on demand without a continuously running background timer.

> **Start working → Forget the app → Check elapsed time on demand → Pause or stop → Learn your patterns locally.**

## Download (No Build Required)

Download the latest ready-to-install Android APK directly from the **Releases** section on the right sidebar (or [**Latest Release**](../../releases/latest)):

1. Open **Releases → Latest** on your Android phone and download **`TTApp-v0.3.0-ai.apk`**.
2. Tap the downloaded APK to install (allow *"Install unknown apps"* if prompted).
3. *(Optional)* For on-device AI briefs, download a `.litertlm` model (e.g. `Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm`, ~328 MB) and import it via **Home → `✦` → Import**.

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/01-time-tracker.png" width="18%" alt="Time Tracker" />
  <img src="docs/screenshots/02-home.png" width="18%" alt="Home Activity Feed" />
  <img src="docs/screenshots/03-insights.png" width="18%" alt="Insights & Shamsi CSV" />
  <img src="docs/screenshots/04-local-ai.png" width="18%" alt="Local AI Insights" />
  <img src="docs/screenshots/05-settings-themes.png" width="18%" alt="Settings & Themes" />
</p>

| Time Tracker | Home | Insights | Local AI | Settings & Themes |
| :---: | :---: | :---: | :---: | :---: |
| Multi-timer strip, swipe-to-flip, zero-scroll layout | Descending workday feed, editable sessions | Daily/Monthly/Yearly stats + Shamsi/Gregorian CSV | On-device `PatternEngine` + LiteRT-LM `Qwen3-0.6B` briefs | 4 animated themes, workday cutoff, JSON backup |

---

## Core Experience

1. Open **Time Tracker**, enter a task/job title (or tap a **Most used** chip) and an optional per-session description.
2. Press **Start** and leave the app. Run multiple tasks simultaneously and switch between them using the top chip strip or horizontal swipe.
3. Tap **Check** to reveal current elapsed time (`HH:MM:SS`) on demand—or tap **Show Time** directly from the lock screen / notification bar.
4. **Pause**, **Resume**, **Stop**, or log past work manually (**From–To** range or **Duration**).
5. Open **Home** to view descending workday cards, tap any session to edit its description/time/workday or fix task typos, and selectively unify duplicate names.
6. Open **Insights** for normalized totals and grouped **CSV export** (Gregorian, Shamsi/Jalali, or Both).
7. Open **Local AI Insights (`✦`)** to inspect learned peak hours, workflow transitions, next-task recommendations, and generate 1-tap offline **Daily Brief**, **Focus Audit**, and **Habit Review** cards.

```mermaid
flowchart LR
    Start[Start 1..N tasks] --> Idle[Phone idle / zero ticking loop]
    Idle --> Check[Check on demand or AOD / Now Bar]
    Check --> Pause[Pause / Resume / Stop]
    Pause --> History[Room DB with non-destructive migrations]
    History --> AI[Local PatternEngine + LiteRT-LM Briefs]
```

---

## Key Features (`v0.3.0-ai`)

| Area | Implementation |
| :--- | :--- |
| **Time Engine** | Wall-clock + monotonic elapsed-time anchors, atomic Room transitions, simultaneous multi-task timers (`active_trackers`) |
| **Workday Policy** | Configurable workday cutoff (default `01:00 AM`) to prevent midnight slicing + 1-tap per-session workday override |
| **Themes & UI** | Jetpack Compose + Material 3 with 4 animated themes (**Cyan**, **Ocean**, **Amber**, **Violet**), cached in `SharedPreferences` for zero cold-start flash |
| **Session Editing** | Auto-saving live descriptions, editable completed sessions (notes, range/duration, workday), inline task title renaming, and selective duplicate unification |
| **Insights & Export** | Normalized task insights, Daily/Monthly/Yearly breakdowns, grouped UTF-8 CSV export with **Gregorian / Shamsi (Jalali) / Both** dates and formula-injection sanitization |
| **Local On-Device AI** | Zero-cloud two-layer intelligence: native Kotlin **`PatternEngine`** (peak window, focus block length, Markov transitions, neglect/fragmentation detection) + **Google LiteRT-LM (`0.19.1`)** running **`Qwen3-0.6B`** (`.litertlm`, GPU with CPU fallback) for structured, non-chat briefs |
| **System Integration** | Home-screen widget and event-driven Android 16+ Promoted Live Notification / Samsung One UI Now Bar & AOD controls synced to the active app theme |
| **Data Safety** | Non-destructive Room migrations (`1 → 2 → 3`), local-only storage, versioned JSON backup & restore |
| **Automated Tests** | **47/47 passing tests** (31 JVM unit tests + 16 Android instrumentation tests on Galaxy S23 Ultra) and clean `:app:lintDebug` (0 errors) |

---

## Tech Stack & Repository Layout

**Kotlin 2.4 · Jetpack Compose · Material 3 · Room/SQLite · Coroutines/Flow · Google LiteRT-LM (`0.19.1`) · Android Live Notifications & Widgets · Gradle**

```text
TTApp/
├── README.md
├── docs/
│   ├── screenshots/             # Device screenshots (Galaxy S23 Ultra)
│   ├── DEVELOPMENT_ROADMAP.md   # Requirements audit and phase tracking
│   ├── ARCHITECTURE.md          # Room entities, migrations, time math
│   ├── DESIGN_SYSTEM.md         # Themes, typography, layout constraints
│   ├── PRODUCT_VISION.md        # Core principles and non-goals
│   ├── USER_FLOWS.md            # Core interaction flows
│   └── TESTING_AND_LIMITATIONS.md
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/java/com/ttapp/
│       │   ├── MainActivity.kt
│       │   ├── HistoryScreen.kt
│       │   ├── TTApplication.kt
│       │   ├── ai/              # PatternEngine (ML) & LocalLlmEngine (LiteRT-LM)
│       │   ├── data/            # Room entities, migrations, repository, BackupIO
│       │   ├── domain/          # TimeMath, TrackerAnalytics, JalaliCalendar
│       │   ├── integration/     # TrackerNotification (AOD/Now Bar) & TrackerWidget
│       │   └── ui/              # Theme, Dialogs, InsightsScreen, AiCoachScreen
│       ├── test/                # 31 JVM unit & edge-case tests
│       └── androidTest/         # 16 Room, Compose UI & Notification tests
└── gradlew.bat
```

---

## Building & Testing on Windows

Prerequisites: **JDK 17+**, **Android SDK Platform 36**, **Android SDK Build Tools 36.0.0**.

```powershell
cd C:\Users\ASUS\Documents\Code\TTApp
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Optional: Setting Up the On-Device LLM (`.litertlm`)

TTApp's statistical **`PatternEngine`** works out of the box with zero model download. To unlock the 1-tap offline **Daily Brief**, **Focus Audit**, and **Habit Review** cards powered by **Google LiteRT-LM (`0.19.1`)**, download a `.litertlm` model (kept outside the APK so app updates stay small and 100% private).

#### Recommended Models

| Model | Size | Notes | Direct Link |
| :--- | :---: | :--- | :--- |
| **Qwen3-0.6B (INT4 Dynamic)** *(Recommended default)* | ~328 MB | Ungated, fast on Snapdragon GPU/CPU, best size-to-speed balance | [Download `.litertlm`](https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm) |
| **Qwen3-0.6B (INT8)** *(Higher precision)* | ~586 MB | Ungated, slightly cleaner phrasing, moderate RAM usage | [Download `.litertlm`](https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm) |
| **Qwen3-1.7B (INT4)** *(Stronger reasoning)* | ~1.1 GB | Ungated, recommended for 8 GB+ RAM flagships | [Model Repo](https://huggingface.co/litert-community/Qwen3-1.7B) |
| **Gemma 3 1B IT (LiteRT-LM)** | ~530 MB | Requires accepting the Hugging Face license first | [Model Repo](https://huggingface.co/litert-community/Gemma3-1B-IT) |

#### Setup Steps

**Option 1 — Directly on your phone (easiest):**
1. Download one of the `.litertlm` files above to your phone's **Downloads** folder.
2. Open **TTApp → Home → `✦` (Local AI Insights)**.
3. Tap **Import** (or **Swap**), select the downloaded `.litertlm` file, and wait a few seconds for it to copy into TTApp's private storage.
4. Select **Daily Brief**, **Focus Audit**, or **Habit Review** and tap **Generate**.

**Option 2 — Push from a PC via ADB:**
```powershell
adb shell mkdir -p /sdcard/Android/data/com.ttapp.timetracker/files/models
adb push Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm /sdcard/Android/data/com.ttapp.timetracker/files/models/
```
Then open **Home → `✦`** and tap the top-right **Refresh** icon if the screen was already open.

---

## Timing Accuracy & Privacy

- Within a boot, duration uses Android's monotonic `elapsedRealtime` clock rather than user-editable wall time.
- All history, analytics, and AI inference stay strictly on-device—no accounts, telemetry, or cloud APIs.
- Room schema upgrades use explicit non-destructive migrations (`MIGRATION_1_2`, `MIGRATION_2_3`) verified by automated tests.
