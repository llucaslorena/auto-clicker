# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Proof-of-concept Android auto-clicker: floating overlay widgets that repeatedly inject taps or recorded swipe gestures, without root, using privileges borrowed from [Shizuku](https://shizuku.rikka.app/) (runs as `shell`, UID 2000). The README's roadmap is a modular engine for multi-point touch scripts/macros.

## Repository layout quirk

The git repository is the `app/` module only. The Gradle root (`settings.gradle.kts`, `gradlew`, `gradle/libs.versions.toml`, root `build.gradle.kts`) lives in the parent directory `../` and is **not** version-controlled. Run Gradle from the parent directory.

## Commands

Run from `..` (the Gradle root). On Windows use `gradlew.bat` (PowerShell: `.\gradlew.bat`); in Git Bash `./gradlew` works.

- Build debug APK: `./gradlew :app:assembleDebug`
- Install on connected device: `./gradlew :app:installDebug`
- Unit tests: `./gradlew :app:testDebugUnitTest`
- Single test: `./gradlew :app:testDebugUnitTest --tests "com.example.autob1.ExampleUnitTest"`
- Instrumented tests (device needed): `./gradlew :app:connectedDebugAndroidTest`
- Lint: `./gradlew :app:lintDebug`

Only template tests exist. Real verification requires a physical device with the Shizuku app running and the Shizuku permission plus "draw over other apps" granted to this app.

Build setup: AGP 9.x (built-in Kotlin, no separate Kotlin plugin), compileSdk/targetSdk 37, minSdk 26, Java 11. Version catalog is `../gradle/libs.versions.toml`; Shizuku, HiddenApiBypass and coroutines are declared inline in [build.gradle.kts](build.gradle.kts).

## Architecture

No XML layouts are used (UI is built in code). The original clicker is `MainActivity` + `ClickerService` in `com.example.autob1`; the touch recorder (phase 1 of a planned record → build script → run script feature) lives in `com.example.autob1.recorder` and is opened from the "☰ Menu" popup on the main screen.

**MainActivity** — programmatic UI (interval, color theme, buttons). Gatekeeps permissions in order: Shizuku binder alive → Shizuku permission → overlay permission, then sends an Intent to `ClickerService` with an `ACTION_*` and extras (`EXTRA_INTERVAL_MS`, min 50 ms; `EXTRA_COLOR_NAME`, a key of `ClickerService.THEMES`).

**ClickerService** — foreground service (`specialUse` type) that owns every overlay. It is driven entirely by Intent actions in `onStartCommand`: `ACTION_ADD`, `ACTION_RECORD_SWIPE`, `ACTION_REMOVE` (by `EXTRA_INSTANCE_ID`), `ACTION_REMOVE_ALL`. Widgets remove themselves by sending `ACTION_REMOVE` back to the service; the service stops itself when no widgets remain. `companion.activeInstances` is static shared state meant for the Activity to read.

Widgets implement `FloatingWidget` and live in `instances`:
- `ClickerInstance` (tap target) is **six separate WindowManager windows**: a non-touchable background square with a transparent circular hole, four touchable drag strips around the hole, and a top semicircle start/stop button (long-press removes). The hole's lower half has no window, so the injected tap at the square's center reaches the app underneath instead of the overlay. Moving the widget means updating all six `LayoutParams` (`moveAll`); keep that geometry in sync with `squareSizePx`/`circleRadiusPx`/`circleOffsetPx` if sizes change.
- `SwipeInstance` is a single draggable pill; its gesture is recorded by the full-screen `GestureRecordOverlayView` as timed `SwipePoint`s and replayed with the original timing.

Touch injection has two tiers:
1. `InputInjector` (preferred): gets the `input` system service binder via Shizuku `SystemServiceHelper`, wraps it in `ShizukuBinderWrapper` so calls run with shell privileges, and reflectively calls `IInputManager.injectInputEvent(event, mode)`. Requires hidden-API access, granted to this process only by `HiddenApiBypass`. Never change the global `hidden_api_policy` setting: it would weaken every app on the phone. Works in screen pixel coordinates.
2. `PersistentShell` (fallback): one long-lived Shizuku `sh` process with `input tap` / `input swipe` lines streamed to stdin. The swipe fallback only replays a straight line from first to last point.

**Touch recorder** (`recorder/`): `TouchRecorderService` captures real touches in any app *without intercepting them*. `TouchscreenProbe` runs `getevent -pl` via Shizuku to find the touch device and its raw axis range; `RawTouchReader` then streams the device node in binary through `cat` (not `getevent` text, whose piped output may buffer), parses `input_event` structs (24 bytes on 64-bit, 16 on 32-bit), and feeds them to `MultiTouchTracker` (pure, unit-tested), which follows every protocol-B slot and emits a gesture from first finger down to last finger up, one path per finger. Two or more fingers are saved as a `MULTI` touch (`RecordedTouch.fingers`); `MultiTouchPlan` (pure, unit-tested) turns those paths into DOWN/POINTER_DOWN/MOVE/POINTER_UP/UP events that `TouchPlayer` injects as multi-pointer MotionEvents, sending ACTION_CANCEL if the run is stopped mid-gesture. The shell fallback replays only the first finger. The service maps raw units to screen pixels for the current rotation (`ScreenMapper`), classifies TAP / LONG_PRESS / SWIPE, ignores touches on its own floating REC bubble, and saves to `TouchStore` (in-memory list persisted as JSON in `files/recorded_touches.json`, written on a single background thread). Saved coordinates are in the same space as `input tap` / `InputInjector`.

**Scripts** (`script/`, phase 2): a `Script` has a name, a required time limit, and a tree of `Step`s (`Touch` by recorded-touch id, `Wait`, `Loop` with nested steps, `RunScript` by script id). Steps are mutable and compared by identity so the editor can select and move them. All tree editing and analysis is pure Kotlin in `ScriptTree` (unit-tested): moves that enter/leave loops at their edges, wrap/unwrap, run-time estimate, and recursion blocking — a script may only call scripts that can never lead back to it (`canCall`), which keeps every run finite. `ScriptStore` persists to `files/scripts.json` and always hands out deep copies. Steps whose touch or script was deleted stay in place and show as missing.

**Running scripts** (phase 3): `ScriptRunner` is pure Kotlin (unit-tested with a fake clock through its `Env` interface). It enforces the time limit itself — checked before every step and loop round, and waits are cut short at the deadline — skips missing touches/scripts, and skips a called script already on the call stack (a guard against stale data). `ScriptRunnerService` runs it on `Dispatchers.Default` after a 3 s countdown, on a snapshot of the stores, with a draggable floating Stop bubble; cancelling the job is how Stop works, and a `SCREEN_OFF` broadcast cancels it too (ignored briefly after the script's own SLEEP/POWER key or `keyevent` shell action). `TouchPlayer` performs touches through `ClickerService.InputInjector` (gestures replayed with their recorded timing) or `ClickerService.PersistentShell`. It also remembers the last injected point, so a script touch landing on the Stop bubble is ignored. `ScriptLauncher` holds the shared permission checks before starting a run.

**Actions** (phase 4): `Step.Action` subclasses (`Key`, `TypeText`, `OpenApp`, `CloseApp`, `Shell`). `ActionCatalog` (pure Kotlin, unit-tested) is the single source of truth: key names → `KEYCODE_` names, help entries with the text syntax (`key BACK`, `type "…"`, `open <pkg>`, …) that phase 5's text scripts will parse, `describe()`, and `shellCommand()` with quoting/package validation so typed text and package names can never inject shell code. `ActionHelpActivity` (the "-h" screen) is generated from it — add new actions there, not in the UI. `ActionPlayer` injects keys/text via `InputInjector` when ready and otherwise runs `shellCommand()` through `ShellExec` (Shizuku `sh -c`, output captured, killed at the time left before the script's limit or on Stop). The runner passes each action that remaining time and collects reported problems for the end-of-run message. Opening apps uses `monkey` through the shell; the editor's app picker relies on the `<queries>` launcher intent in the manifest.

**Text scripts** (phase 5): `ScriptText` (pure Kotlin, unit-tested) formats a `Script` as text and parses it back: a tokenizer (words, quoted strings, braces, `#` comments; newlines insignificant except that values must share their keyword's line) and a recursive block parser that collects every error as `line N: …` and recovers per line. Saved data is reached only through its `Lookup` (script names → ids, `canRun` recursion check, touch existence). `ScriptTextActivity` edits/creates a script from text and confirms shell commands before saving; `ScriptListActivity` exports via `CreateDocument` and imports via `OpenDocument` into that screen (not saved until checked). New text syntax must be added to both `ScriptText` and `ActionCatalog` (the -h screen).

Click/swipe loops are coroutines in `serviceScope` on `Dispatchers.IO`; any view access (e.g. reading the widget position each tap) must hop to `Dispatchers.Main`.
