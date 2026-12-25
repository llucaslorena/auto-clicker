# Auto-clicker: the project in detail

This document tells how the project was built, phase by phase, how to use every part of it, and why some things work the way they do. For a short overview and the install steps, see the [README](../README.md).

## Contents

1. [The idea](#the-idea)
2. [How it was built](#how-it-was-built)
3. [How to use it](#how-to-use-it)
4. [How it works inside](#how-it-works-inside)
5. [Limits and decisions](#limits-and-decisions)
6. [Test checklist](#test-checklist)
7. [Design improvement plan](#design-improvement-plan)
8. [Ideas and next steps](#ideas-and-next-steps)

## The idea

The app records the touches you make, lets you build scripts from them, and replays those scripts with the waits and loops you choose. The original auto clicker (floating tap and swipe widgets) stays as it is; the new tools open from the **☰ Menu** button on the first screen.

A script is a list of steps, run top to bottom. A step can be a touch, a wait, a loop that repeats other steps, or another script. Because a loop can hold anything, loops can sit inside loops.

Example: tap once to open a screen, then repeat 3 times: tap at the top, tap at the bottom.

```
script "Open and farm"
  tap #12                      (opens the screen)
  wait 800 ms
  loop 3 times
    tap #15                    (top)
    wait 300 ms
    tap #16                    (bottom)
    wait 300 ms
  run script "Close popup"     (a script reused inside another)
```

Each touch can be performed with plain `input tap x y` and `input swipe` shell commands, plus waits, so every script can also be written as an ADB-style command list.

### The phases

```mermaid
flowchart LR
    A["<b>1 · Record touches</b><br/>Listens to every touch<br/>Saves the list of touches<br/><i>Built</i>"]
    B["<b>2 · Build scripts</b><br/>Pick touches, set waits<br/>Group steps into loops<br/><i>Built</i>"]
    C["<b>3 · Run scripts</b><br/>Plays steps in order<br/>Stops at the time limit<br/><i>Built</i>"]
    D["<b>4 · More actions</b><br/>Keys, typing, apps, shell<br/>Actions help (-h)<br/><i>Built</i>"]
    E["<b>5 · Text scripts</b><br/>Write scripts as text<br/>Import and export<br/><i>Built</i>"]
    F["<b>6 · Triggers</b><br/>Wait for a tap, an area,<br/>a button or a color<br/><i>Built</i>"]
    G["<b>7 · Photo and dark screen</b><br/>Take photos and videos<br/>Run with the screen dark<br/><i>Built</i>"]
    H["<b>8 · Control flow</b><br/>switch, while, on, and,<br/>stop and break<br/><i>Built</i>"]
    A -- touches --> B
    B -- scripts --> C
    D -- new step types --> B
    D -. "same names as -h" .-> E
    E -. "scripts" .-> B
    F -- new step types --> B
    G -- photo / video step --> B
    G -. "dark screen" .-> C
    F -. "conditions" .-> H
    H -- new step types --> B
    H -. "video while held" .-> G
    B -. "a script can run another script,<br/>loops can sit inside loops" .-> B
    classDef done fill:#e3f5e1,stroke:#2e9e44,stroke-width:2px,color:#111;
    class A,B,C,D,E,F,G,H done
```

Recorded touches and actions are the building blocks of scripts, and scripts are what the runner plays on the screen. Phase 5 lets scripts also be written as text, using the action names from the help screen.

## How it was built

The project started as a plain auto clicker and grew, one phase at a time, into a small scripting engine for the touchscreen. Most of the code was written with an AI assistant (Claude Code), step by step: each phase was first planned, then built, then tested on a real phone (a POCO M8 5G running Android 16 / HyperOS) before the next one started. The commit history follows the same order.

### Before the phases: the clicker (September to October 2026)

- A floating overlay with a target you drag over the spot to tap, a start/stop button and an interval setting.
- Several targets at once ("multiple float display").
- **Fast touches without root:** touches were first sent with `input tap` through a shell. Then the app learned to call Android's input service directly (`IInputManager.injectInputEvent`) through Shizuku's binder, with the shell user's rights. That is much faster, and it is still the main way every touch, key and text is sent.
- Swipe widgets: record a swipe once and replay it with its real timing.

### Phase 1: record touches (December 2026)

- **Goal:** record the touches you make in any app, without getting in their way.
- **First problem:** an app can't see touches in other apps. The answer was to read the touchscreen's raw events through Shizuku, the way `getevent` does, so the touch still reaches the app under your finger.
- **Second problem:** `getevent`'s text output arrives in bursts when it is piped, so touches came in late. The recorder now reads the device node in binary with `cat` and decodes the Linux `input_event` structures itself (24 bytes each on 64-bit phones, 16 on 32-bit ones).
- **Mapping:** raw touchscreen units are mapped to screen pixels for the current rotation.
- **Sorting:** each touch is sorted into tap, long press or swipe.

### Phase 2: build scripts

- **Scripts:** named lists of steps (touches, waits, loops, other scripts), each with a required time limit.
- **No recursion:** the main rule, chosen from the start, is that a script can never run itself, even through other scripts. Together with the time limit, this keeps every run finite.
- **Pure, tested logic:** the tree editing (moving steps in and out of loops, the run-time estimate, the recursion check) is plain Kotlin with unit tests.

### Phase 3: run scripts

- **Runner:** it plays the steps with the same fast touch method, shows a floating bubble with the progress, and stops at the time limit or when you tap the bubble.
- **Testable timing:** the runner is pure Kotlin too, and tested with a fake clock.

### Phase 4: more actions

- **New actions:** keys, typing text, opening and closing apps, and shell commands.
- **One source of truth:** a single catalog lists every action, its text form and its help. The **-h** help screen is generated from it, so it can't go out of date.
- **A bug on the phone:** actions "did nothing". Waiting for a shell command with `exitValue()` failed in a different way through Shizuku's binder. The fix waits on `alive()` instead, and actions worked.

### Phase 5: text scripts, import and export

- **Text form:** scripts can be written as text using the same words as the help screen, with every error reported by line number.
- **Files:** scripts can be exported to files and imported back.
- **Shell safety:** shell commands in an imported file are always shown and confirmed before saving.

### Between phases 5 and 6: hardening

- **A security review found four things to fix:**
  1. The app used to change the phone's global `hidden_api_policy` setting. That weakened every app, so now only this app's process gets access (HiddenApiBypass).
  2. Touches on the lock screen could be recorded, which could capture a PIN. They are skipped now.
  3. Touches and scripts went into phone backups. They are left out now.
  4. Typed text and shell output appeared in the logs. They don't anymore.
- **Multi-touch:** several fingers at once, such as a pinch zoom. Every finger is followed and replayed as one multi-pointer gesture.
- **Script management:**
  - delete several scripts at once;
  - export several scripts to a folder, one file each, and import several files checked together.
- **Calls only:** a script that only calls other scripts counts as valid.
- **Screen off:** turning the screen off stops a run.

### Phase 6: wait for something

- **What it adds:** waiting for a tap, a tap in an area, a volume button or a color on the screen.
- **Taps and buttons:** read from the raw input devices, like the recorder. The app only listens.
- **Colors:** read from a `screencap` of the screen.
- **Picking on screen:** a see-through layer to pick the point, the color or the area on the real screen.

### Phase 7: photo, video and dark screen

- **Photos and videos:** with a chosen camera, zoom, flash or light, and sound.
- **The camera needs a visible app,** so a tiny camera window opens in the corner for each photo.
- **The window would not shrink:** Android resets a floating window to its default size while setting its content, so the size has to be set *after* that.
- **Photos sometimes missing,** for four reasons:
  1. a new request could reach a camera window that was still closing, and get lost;
  2. one camera error ended the step;
  3. a failed capture went unnoticed;
  4. a camera could be left open.
- **The fix:** always a fresh window, up to 3 tries, a watchdog for a photo that never arrives, and the camera always closed.
- **Also built:**
  - a dark screen while running: minimum brightness plus a dark layer touches pass through;
  - a start delay setting;
  - deleting several touches.

### Phase 8: control flow

- **Why:** the old "wait for X, else continue or stop" was too limited.
- **The new design,** inspired by programming languages:
  - **switch:** one structure that waits for the first of several conditions, with an optional else; an "if" is a switch with one condition, and a plain wait is a switch with none;
  - **while:** repeats while a condition holds;
  - **on:** handlers that react at any moment;
  - **stop** and **break**.
- **Old scripts** are converted automatically.
- **Later additions:**
  - `and`, for things at the same time (both volume buttons, two fingers);
  - videos that record only while a condition holds;
  - pickers that show the area, the point and a grid of colors.

## How to use it

Each part, in the order it was built. The in-app **Actions help (-h)** screen lists every step and its text form.

### Phase 1: Record touches

The app listens to every touch on the screen, in any app, and keeps a saved list of them. It only listens, so the app under your finger still works normally.

1. Open **☰ Menu → Touch Recorder** and press **Start recording**.
2. The app checks that Shizuku is running and allowed, and that it may draw over other apps.
3. The app goes to the background and a red **REC** bubble appears. You use the phone normally.
4. Through Shizuku, the app finds the touchscreen (`getevent -pl`) and reads its raw events.
5. Each time a finger lifts, the touch is turned into screen pixels (taking rotation into account) and sorted into a type:
    - **Tap**: short press that does not move.
    - **Long press**: held 500 ms or more without moving.
    - **Swipe**: the finger moved; the path is kept.
    - **Multi-touch**: two or more fingers together, such as a pinch zoom or a two-finger swipe. One path is kept per finger, with the moments each finger went down and lifted.
6. Touches on the REC bubble are skipped. Each other touch is saved right away.
7. Tap the REC bubble (or **Stop** in the notification) to finish. The list screen opens.

For privacy, touches made while the lock screen is showing (from screen off until just after unlocking) are never recorded, and recorded touches and scripts are left out of phone backups.

What is saved for each touch:

| Field | Meaning |
| --- | --- |
| Id | Number used to pick the touch in a script |
| Recording | Which recording session it belongs to |
| Type | Tap, long press or swipe |
| Start (x, y) | Where the finger went down, in screen pixels |
| End (x, y) | Where a swipe ended |
| Held for | How long the finger stayed down |
| Wait before | Time since the previous touch lifted |
| Path | Sampled swipe points (up to 100) |
| Fingers | Multi-touch only: one sampled path per finger |

In the list you can tap a touch to see its details and its `input` command, long-press a touch to rename it (e.g. "Open menu") or delete it, and long-press a recording to delete it. Names also show when you pick touches for a script. The list is kept between restarts.

Known limits: multi-touch is replayed only in fast mode (the `input` shell fallback can move one finger, so it plays the first finger alone); up to 10 fingers; touches on the notification shade or on clicker widgets are recorded too; landscape positions are not yet tested on a real phone.

### Phase 2: Build scripts

Chosen touches become named, saved scripts made of steps, each with a required time limit. Nothing is copied: a step points to a touch by its id, so the same touch can be used in many scripts. Every change is saved at once.

| Step | Settings | What it does |
| --- | --- | --- |
| Touch | Touch id | Performs one recorded tap, long press or swipe |
| Wait | 1 ms to 1 hour | Pauses before the next step |
| Loop | 1 to 10,000 times, list of steps | Repeats the steps inside it |
| Run script | Script name | Runs another saved script, then continues |

1. Open **☰ Menu → Scripts** and press **+ New script**; give it a name.
2. Set the **time limit** in seconds (default 60 s). The screen shows the estimated run time next to it, in red when the script is longer than its limit.
3. Press **+ Touches**: tick the recorded touches you want. **Copy the recorded waits** (on by default) adds a wait before each touch equal to the real pause you made between them.
4. Tap steps to select them. New steps are added after the last selected step, or at the end.
5. **↑ Up / ↓ Down** move one step. At the edge of a loop, the step enters or leaves the loop.
6. Select steps at the same level and press **Loop**; set how many times it repeats. A loop can be put inside another loop. **Unloop** takes the steps back out.
7. **+ Control → Wait a time** adds a pause (Phase 8); **+ Script** adds another saved script as one step.
8. Long-press a step to change its value (wait time, loop count).
9. In the scripts list, long-press a script to rename, duplicate or delete it.
10. **Delete…** in the scripts list deletes several scripts at once: tick the ones to delete (or **Select all**), or choose **Delete all scripts**. One confirmation lists them and warns about scripts that run them. Recorded touches are kept.

Rules:

- No recursion: a script can only add scripts that can never lead back to it, so A → B → A is impossible.
- Every script has a time limit, from 1 second to 24 hours. There are no endless loops.
- Deleting a touch or a script that a script uses shows a warning; the step stays and is marked as missing.

### Phase 3: Run scripts

The runner plays a script back on the screen, step by step, using the same touch method the auto clicker already uses.

1. Press **Run script** in the editor, or long-press a script in **Scripts** and choose **Run**. The app checks Shizuku and the overlay permission, then goes to the background.
2. A floating bubble counts down (3 seconds by default; change it in **☰ Menu → Settings**, 0 to 60 s), so you can open the screen the script should run on. Tapping it during the countdown cancels the run. The screen stays on for the whole run, so long waits don't let it time out.
3. The runner goes through the steps from top to bottom:
    - **Touch**: performs the touch with the fast Shizuku method, replaying long presses and swipes along their recorded path and timing; if that is not available, it sends `input tap` or `input swipe` instead.
    - **Wait**: pauses for the set time.
    - **Loop**: runs its inner steps the set number of times, then moves on.
    - **Run script**: runs that script's steps, then comes back and continues.
4. Loops inside loops work by the same rule: the inner loop finishes all its rounds before the outer loop starts its next round.
5. The bubble shows where the script is (for example "loop 2/3 › step 4/4"), the time used against the limit, and the number of touches.
6. Tapping the bubble (or **Stop** in the notification) ends the run at once, even in the middle of a wait. Turning the screen off with the power button stops it too (unless the script itself pressed `key SLEEP` or `key POWER`). The run also stops by itself when the script's time limit is reached. A message at the end says how the run ended.

Details:

- The run uses the touches and scripts as saved when it started; editing during a run does not change it.
- Deleted touches and scripts are skipped and counted in the end message.
- A script touch that lands on the bubble does not stop the run. Drag the bubble away from the spots the script touches.
- Only one script runs at a time.

Example for the script above: tap #12, wait 800 ms, then 3 rounds of (tap #15, wait 300 ms, tap #16, wait 300 ms), then the steps of "Close popup".

### Phase 4: More actions

Besides recorded touches, a script can now press keys, type text, open and close apps, and run shell commands. In the editor, press **+ Action**.

| Action | Text form | What it does | Same as (ADB) |
| --- | --- | --- | --- |
| Key | `key BACK` | Presses a key or button: Home, Back, Recents, Enter, Delete, arrows, volume, media keys, wake/sleep, screenshot and more | `input keyevent KEYCODE_BACK` |
| Type text | `type "hello world"` | Types into the field that has focus (keyboard characters only, no emoji) | `input text 'hello%sworld'` |
| Open app | `open com.whatsapp` | Opens an app, chosen from a list of installed apps or typed as a package name | `monkey -p com.whatsapp -c android.intent.category.LAUNCHER 1` |
| Close app | `close com.whatsapp` | Force-stops an app, so the next open starts fresh | `am force-stop com.whatsapp` |
| Shell command | `shell "cmd statusbar expand-notifications"` | Advanced: runs any command through Shizuku and waits for it | (the command itself) |

How they run:

- Keys and typing use the fast Shizuku method, like taps; the rest runs as a shell command through Shizuku.
- The script's time limit still applies: a slow action or command is stopped when the limit is reached.
- Problems, such as an app that is not installed or a failing command, are listed in the message at the end of the run.
- Shell commands run with shell permissions **without asking**. The app warns about this when you add one. Test commands first on a PC with `adb shell <command>`.

**Actions help (-h):** open **☰ Menu → Actions help (-h)**, or **+ Action → ? Actions help** in the editor. It lists every step a script can use, with its text form, an example, the equivalent ADB command, and all key names. It is generated from the same list the app uses, so it is always up to date.

### Phase 5: Write, import and export scripts

Scripts can also be written as plain text, using exactly the lines shown in Actions help (-h):

```
name "Open and farm"
limit 2m
# a comment
open com.example.game
wait 3000
touch 12   # Open menu
wait 800
loop 3 {
  touch 15
  wait 300
  touch 16
  wait 300
}
key BACK
run "Close popup"
```

1. **Scripts → ✎ Write** starts a new script as text. Long-press a script → **Edit as text** (or **✎ Edit as text** in the editor) shows a saved script as text.
2. **Check** reads the text line by line and lists every problem with its line, e.g. `line 7: unknown key VOLUMEUP`. Nothing is saved until the text is correct.
3. **Save** stores it as a normal script with the same rules: `limit` from 1 s to 24 h (default 60 s), and `run` only accepts scripts that can never lead back to this one.
4. Long-press a script → **Export file** saves it as a `.txt` file (Downloads, Drive, …). **⤓ Import** opens a file in the text screen, already checked, to review before saving.
5. Saving shows every shell command of an imported file, and any new shell command typed in, and asks before saving.
6. **⤒ Export…** saves several scripts at once, one `.txt` file each, into a folder you choose: tick the scripts (or **Export all**). Scripts that they run are exported too, so the files work on another phone.
7. **⤓ Import** also accepts several files at once (long-press to select more than one). They are checked together, so one file can `run` a script from another. Nothing is imported if any file has a problem; otherwise one summary lists the scripts, renames any whose name is already used (e.g. "Farm (imported)"), shows every shell command, and asks before saving.

Text rules:

| Line | Meaning |
| --- | --- |
| `name "…"` | Script name (optional) |
| `limit 90` / `limit 90s` / `limit 5m` / `limit 1h` | Time limit, whole seconds (optional) |
| `wait 500` / `wait 2s` / `wait 1m` | Wait; a plain number is milliseconds |
| `# …` | Comment until the end of the line |

- Line breaks and spaces don't matter (`loop 3 { touch 15  wait 300 }` works), but each value must be on the same line as its word.
- Texts go in double quotes; write `\"` for a quote inside. Curly quotes from phone keyboards also work.
- `touch <id>` uses the touches recorded on the phone. On another phone the ids point to nothing: those steps are warned about and skipped when running.
- `run "<name>"` finds the script by name: among the files imported together first, then among the saved scripts. A step whose script was deleted is exported as a comment.

### Phase 6: Conditions (triggers)

Conditions a script can wait for. Since Phase 8 they are used in `switch`, `while` and `on` (below); the old `wait for …` lines still open, as switches. The conditions:

| Step | Text | Waits until |
| --- | --- | --- |
| Wait for a tap | `wait for tap` | You touch the screen anywhere |
| Wait for a tap in an area | `wait for tap in <left> <top> <right> <bottom>` | You tap inside that rectangle (you can draw it on the real screen) |
| Wait for a button | `wait for button VOLUME_UP` (or `VOLUME_DOWN`) | You press that button |
| Wait for a color | `wait for color <x> <y> <RRGGBB> [tolerance <0-255>]` | That pixel shows the color (you can pick the point and its color on the real screen) |

- Old files: `wait for <condition> [max <time>] [else continue]` is read as `switch within <time> { <condition> { } else { stop } }` (no else with `else continue`).
- The app only listens: your tap still reaches the app under it, and the button still changes the volume. The script's own touches never count as your tap, and neither do taps on the Stop bubble.
- Taps and buttons are read from the raw input devices through Shizuku, like the recorder. The color is checked with `screencap` (one pixel, no screenshot is saved), about once every 1.2 s on the test phone, so it must stay on screen for 1 to 1.5 s (see [Limits and decisions](#a-color-must-stay-on-screen-for-about-1-to-15-seconds)).
- **Pick on screen**: the editor goes to the background and a floating button waits while you open the screen you want; tap it, then tap the point (or drag the area) on a see-through layer. The editor comes back with the values filled in.
- The time limit still applies to every wait, so a trigger that never comes can't keep a script running forever.

### Phase 7: Photo and dark screen

**Photo** (`+ Action → Take a photo`, or `photo <camera> [zoom 2x] [flash off|on|auto]`):

1. Pick the camera from the list this phone gives apps, e.g. "Back · 29 mm (camera 0)" or "Front". Some phones also give separate lenses of a multi-lens camera, written `camera:lens`, e.g. `photo 0:4`. The ids of your phone are at the end of the Actions help screen.
2. Choose the zoom (1x to 10x, digital; if the camera allows less, it uses its maximum and the end-of-run message says so) and the flash: off, on or auto.
3. When the step runs, a small camera window shows in the corner for about 2 seconds (Android only lets visible apps use the camera), focus and exposure settle, and the photo is saved to the Gallery in **Pictures/AutoClicker**.
4. The app asks for the camera permission the first time you add a photo step.

**Video** (`+ Action → Record a video`, or `video <camera> <time> [zoom 2x] [light on] [mute] [while|when <condition>]`, e.g. `video 0 30s zoom 2x light on`):

1. Pick the camera and zoom like a photo, the length (1 s to 1 h), the light (the flash stays on while recording) and the sound.
2. The small camera window records for that time, then the video (Full HD MP4) is saved to the Gallery in **Movies/AutoClicker**. The run waits for it, and the run-time estimate counts it.
3. If the script's time limit comes first, the video is cut short and still saved; pressing Stop also saves what was recorded.
4. Sound needs the microphone permission, asked when you choose sound. Without it the video is recorded silent and the end-of-run message says so.
5. Record only while something holds (a Phase 8 condition, read as a state like in a `while`). The time is then the most it records:
   - `video 0 60s while tap` starts now and stops when you lift your finger. If no finger is down at the start, nothing is recorded.
   - `video 0 60s when tap` first waits for a finger (as long as the time limit allows), then records while it stays down.
   - It works with any condition, e.g. `video 1 5m when button VOLUME_UP` records while you hold volume up. If you let go while the camera is still starting, a clip of about 1 s is kept.

**Dark screen** (**☰ Menu → Settings → Dark screen while running**): every run lowers the brightness to the minimum and covers the screen with a dark layer that touches pass through. Android only lets touches pass through another app's layer when it is at most 80% dark, so the screen is very dim rather than fully black. Your brightness comes back when the run ends, even if it is stopped, and again on the next run if the app was closed in the middle of one. The Stop bubble stays on top.

### Phase 8: Control flow

One structure, `switch`, waits for something to happen and branches; `while` repeats, `on` reacts at any moment, and `stop` / `break` end things early. Add them with **+ Control** in the editor, or as text:

```
on button VOLUME_DOWN { key HOME  stop }   # at any moment: go home and end the run

switch within 30s {                         # wait up to 30 s for the FIRST of these
  tap in 0 0 500 500 { key BACK }
  button VOLUME_UP   { run "Other" }
  color 540 1200 33CC66 tolerance 10 { stop }
  else { type "nothing happened" }          # none of them in 30 s
}
wait 2s                                     # a switch with no conditions: a plain pause
while color 540 1200 33CC66 { touch 4 }     # repeat while the pixel shows that color
while not tap { touch 7  wait 1s }          # repeat until you tap
while 1 { touch 2  switch within 1s { tap { break } } }

switch within 30s {                         # things at the same time, with and
  button VOLUME_DOWN and button VOLUME_UP { photo 0 }
  tap and tap { key BACK }                  # two fingers at once
}
```

| Step | Text | What it does |
| --- | --- | --- |
| Switch | `switch within <time> { <condition> { … } … else { … } }` | Watches all its conditions at once and runs the branch of the first one that happens. If none happens in time it runs `else`, or goes on when there is no else. Leave out `within …` to wait as long as the time limit allows. One condition plus else works as an if. |
| Wait | `wait <time>` | A switch with no conditions: just the pause. |
| While | `while [not] <condition \| 1> { … }` | Repeats while the condition holds, checked before each round. In a while, `tap` means a finger is on the screen, `tap in …` a finger held in the area, `button …` the button held, `color …` the color shown now. `1` is always true; `not` turns a condition around. |
| On | `on <condition> { … }` | At the top of a script. Whenever the condition happens, the step in progress is interrupted, these steps run, then the script goes on by restarting that step. A color counts each time it appears. |
| And | `<condition> and <condition> …` | All at the same time, read as states (a finger down, a button held, the color shown). In a switch or on it happens the moment the last one joins while the others are still held. Each tap needs its own finger: `tap and tap` is two fingers, `tap in A and tap in B` one finger in each area. In a while, `not` goes with the condition right after it. In the editor: **Several at the same time (and)** in the condition list. |
| Stop | `stop` | Ends the run. |
| Break | `break` | Leaves the loop or while it is in. Inside `on`: leaves the loop the script is in at that moment. |

- In the editor: **+ Control** adds them. Long-press a switch to change its time, add conditions, or add / remove else; long-press a condition row to change it. A step in the wrong place (a `break` outside loops, `on` inside a block, else not last) shows in red.
- Moving steps with ↑ / ↓ goes into and out of switch branches, like loops. Branches move only inside their switch, and else stays last.
- The time limit caps everything: a `while 1` or a switch that never fires still ends at the limit. A while counts as "up to the limit" in the estimate; a switch counts its whole time plus its longest branch.
- Old scripts are converted when the app opens them: each wait becomes a pause, and each wait-for becomes a switch with `else { stop }` (none if it had "else continue").

### Settings

**☰ Menu → Settings** holds the start delay (seconds of countdown before a script starts, 0 to 60, default 3) and the dark screen switch.

## How it works inside

A short map of the code (package `com.example.autob1`). The full architecture notes for developers are in [CLAUDE.md](../CLAUDE.md).

- **Shizuku** gives the app the rights of the `shell` user (like `adb shell`), without root. Everything that needs more than a normal app can do goes through it.
- **Sending touches, keys and text:** `InputInjector` calls Android's hidden `IInputManager.injectInputEvent` through Shizuku's binder. `HiddenApiBypass` lets only this app's process use hidden APIs. If injection is not available, a long-lived Shizuku shell runs `input tap` / `input swipe` instead.
- **Reading touches and buttons:**
  - `TouchscreenProbe` / `KeyDeviceProbe` find the devices with `getevent -pl`.
  - `RawTouchReader` / `RawInputReader` stream `/dev/input/eventN` in binary.
  - `MultiTouchTracker` follows every finger, in Linux multi-touch protocol B.
  - The app only listens, so input still reaches its target.
- **Scripts:**
  - `Script` / `Step` / `Condition` are the model.
  - `ScriptTree` edits and checks the tree.
  - `ScriptText` reads and writes the text form.
  - `ScriptStore` keeps scripts as JSON.
  - `ScriptRunner` plays them.
  - All of these are plain Kotlin with unit tests.
- **During a run:**
  - `ScriptRunnerService` owns the Stop bubble.
  - `ConditionWatcher` watches taps, buttons and colors.
  - `ActionPlayer` runs actions.
  - `CameraActivity` takes photos and videos.
  - `DarkScreen` dims the screen.
- **Colors:** `ScreenColor` reads one pixel through `screencap | tail -c … | head -c 4`, without saving a screenshot.
- **Camera:**
  - Camera2 does the capture, and `MediaRecorder` records video.
  - Files are saved through MediaStore.
  - The camera runs in a small dialog-style activity in its own task, because Android only lets a visible app use the camera.

## Limits and decisions

Things that work the way they do on purpose, with the reason for each.

### A color must stay on screen for about 1 to 1.5 seconds

A color condition (in a switch, on, while or `and`) does not watch the screen continuously:

- **One check is one screenshot:** each check takes a full screenshot with `screencap` through Shizuku and reads one pixel from it. On the test phone one screenshot takes about 1 second, the screen being about 10 MB of pixels, and the app pauses 0.15 s between checks.
- **What that means:** the app sees the screen roughly once every 1.2 seconds. A color that appears and disappears between two screenshots is missed. For example, moving a colored object quickly over the point did not fire the action.
- **What works well:** things that stay on screen for a while, such as a button that appears, a popup, or a loading screen that ends.
- **What doesn't work:** anything that only flashes past.

### Why the faster way (screen recording) was not built

Android can stream the screen to an app (MediaProjection, the API behind screen recording). With it, the app could read a fresh frame many times a second and catch a color change within about 0.05–0.1 s. It was deliberately not built, for two reasons:

- **Privacy and consent:**
  - Recording the whole screen all the time is more power than an auto-clicker should have.
  - Android asks for screen-capture consent for good reason, and the screen-sharing icon would stay in the status bar for the whole run.
  - Shizuku could grant the consent automatically, but HyperOS may still show the prompt, and silently capturing the screen is not something this app should do.
- **Battery and simplicity:**
  - Capturing frames continuously costs battery, and it adds a fragile permission flow that can differ from phone to phone.
  - The slow, simple screenshot is enough for the colors scripts actually wait for, which usually stay on screen for more than 1–2 seconds.

If a real use ever needs fast colors, this stays possible; see [Ideas and next steps](#ideas-and-next-steps).

### Other limits

- **Volume buttons still change the volume.** The app only listens to the buttons; it never blocks them.
- **Your touches, not the script's:**
  - The script's own injected touches never trigger its tap conditions, and neither do taps on the Stop bubble.
  - A single `tap` condition fires when the finger lifts. Inside an `and`, a tap counts while the finger is down, because the parts must all hold at the same time.
- **The camera needs a visible window:**
  - That is why a small window opens in the corner.
  - Photos and videos can't be taken with the screen off or locked; the step then ends after 3 s with a message.
  - Before giving up, the camera is opened up to 3 times.
- **The dark screen is at most 80% dark.** Android only lets touches pass through another app's window when that window is at most 80% opaque. The screen is very dim, not fully black.
- **Multi-touch replay needs the fast method.** The shell fallback can only move one finger.
- **Only one script runs at a time.**

### Design decisions

- **No recursion:** a script can never run itself, directly or through other scripts.
- **Every script has a time limit,** from 1 s to 24 h. Loops have a fixed number of rounds, and even `while 1` ends at the limit. There are no endless runs.
- **New scripts copy the recorded waits** by default; a checkbox turns it off.
- **Control flow is one structure, `switch`:**
  - it is written with `within` for its time;
  - when nothing happens and there is no else, the script just goes on;
  - an `on` handler interrupts the step in progress, runs, and then restarts that step.
- **The phone's global `hidden_api_policy` setting is never changed:** it would weaken every app on the phone. Only this app's process gets hidden-API access.
- **Shell commands are always shown before saving** an imported or edited script, because they run with shell rights without asking.

## Test checklist

A box is ticked only after the test passed on a real phone.

- [x] Phase 1: record touches and keep the list
- [x] Test Phase 1 on a real phone, in portrait and landscape
- [x] Phase 2: script list screen (new, rename, duplicate, delete)
- [x] Phase 2: pick touches from the recorded list
- [x] Phase 2: reorder steps, edit waits, put steps in a loop
- [x] Phase 2: add a script inside a script, blocking recursion
- [x] Phase 2: time limit per script, with run-time estimate
- [x] Test Phase 2 on a real phone
- [x] Phase 3: runner with floating Stop button and time limit
- [x] Phase 3: progress shown while running
- [x] Test Phase 3 on a real phone
- [x] Phase 4: key, type text, open app, close app and shell command actions
- [x] Phase 4: Actions help (-h) screen
- [x] Test Phase 4 on a real phone
- [x] Phase 5: write scripts as text, with line-by-line errors
- [x] Phase 5: export to a file and import a file, confirming shell commands
- [x] Export several scripts to a folder (one file each) and import several files at once
- [x] Test exporting and importing several files
- [x] Test Phase 5 on a real phone
- [x] Multi-touch: record and replay several fingers at once (pinch zoom)
- [x] Test multi-touch on a real phone
- [x] Turning the screen off stops a script run
- [x] Test the screen-off stop on a real phone
- [x] Privacy: no recording on the lock screen, touches and scripts left out of backups
- [x] Test that the lock screen is not recorded
- [x] Settings: start delay for all scripts (0 to 60 s)
- [x] Delete several or all touches at once
- [x] Keep the screen on while a script runs
- [ ] Test the start delay, deleting several touches and the screen staying on
- [x] Phase 6: wait for a tap, a tap in an area, a button or a color, with max time and else continue
- [x] Phase 6: pick the area or the point and its color on the real screen
- [ ] Test Phase 6 on a real phone
- [x] Phase 7: photo action with a chosen lens, zoom and flash, saved to the Gallery
- [x] Phase 7: video action with length, zoom, light and sound, saved to the Gallery
- [x] Phase 7: dark screen while running
- [ ] Test Phase 7 on a real phone
- [x] Phase 8: switch with several conditions and else, wait as a switch without conditions
- [x] Phase 8: while (with not and 1), on handlers, stop and break
- [x] Phase 8: old wait and wait for steps and files converted
- [ ] Test Phase 8 on a real phone
- [x] Conditions joined with and (both buttons, several fingers at once)
- [x] Video that records while or when a condition holds
- [ ] Test and-conditions and the video hold on a real phone

## Design improvement plan

The app works, but it doesn't look good. This is the plan to improve its design; nothing of it is built yet.

### Where it stands today

- **No layouts or components:** every screen is built in code from plain buttons, text and chains of pop-up dialogs.
- **No shared theme:** colors, sizes and spacing are chosen screen by screen.
- **No icons:** text symbols (⑂ ◆ ↻ ⚡ ■) stand in for them.
- **The script editor** is a flat list with indentation, and steps move with ↑ / ↓ buttons.
- **Permissions** are asked for with short toast messages.

### Goals

- **One look:** consistent everywhere (Material 3), in light and dark mode.
- **Navigation:** clear, with fewer dialogs inside dialogs.
- **Script trees:** easy to read, with blocks you can see at a glance.
- **Comfort:** good touch target sizes, contrast and screen-reader support.

### Steps (each one a small phase of its own)

1. **A small design system in code:**
   - a Material 3 theme with the app's colors (and the phone's dynamic colors);
   - a type scale and spacing in dp;
   - helper functions for the common pieces (card, section title, primary and secondary button, list row), so every screen uses the same parts.
2. **Main screen and menu:**
   - a top bar;
   - cards for Clicker, Recorder and Scripts instead of the ☰ popup;
   - a first-run setup screen that walks through Shizuku, its permission and the overlay permission, with a status check for each.
3. **Script list:**
   - cards with the name, the estimated time and the last run;
   - a floating + button;
   - a menu or swipe for rename, duplicate, export and delete.
4. **Script editor:**
   - real icons for each step type;
   - switch, loop, while and on drawn as nested cards with a colored edge, that can be folded;
   - drag to reorder;
   - a bottom bar for add, loop and delete.
5. **Dialogs to bottom sheets:** the condition, camera and action pickers become bottom sheets or full-screen editors, keeping the screen previews.
6. **Floating parts:** the clicker target, the REC and Stop bubbles and the screen-picker bar restyled to match.
7. **Accessibility pass:**
   - descriptions for screen readers;
   - 48 dp touch targets;
   - contrast checked in light and dark.

**How:** each step starts with a mockup of the screens to review, then it is built and tested on the phone.

## Ideas and next steps

- **A ready-to-install APK:** a signed release on GitHub Releases, so others can install the app without building it. It needs:
  - a release signing key, kept out of the repository;
  - a `release` build (`./gradlew :app:assembleRelease`);
  - a versionCode / versionName bump for each release;
  - a clear note that the app only works with Shizuku running.
- **The Gradle root in the repository:** today the repository holds only the `app` module, plus a copy of the root build files in [`build-setup/`](../build-setup/). Putting the whole Gradle project under git would make a clone build directly.
- **Faster color reading,** only if a real use needs it (see [Why the faster way was not built](#why-the-faster-way-screen-recording-was-not-built)).
- **Running without Shizuku,** with the options from the earlier next-steps notes: an accessibility service for touches, or root.
- **The [design improvement plan](#design-improvement-plan).**
