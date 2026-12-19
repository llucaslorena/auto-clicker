# auto-clicker

A Proof of Concept for Android touch automation, designed to generate and execute programmable screen-click scripts.

### Overview
* **Technical Focus:** Shizuku API, ADB Kernel Events (`sendevent`), Android System APIs, Git.
* **Core Architecture:** Developed an early-stage proof-of-concept for low-latency touchscreen automation using system-level event dispatching to automate repetitive tasks on Android.
* **Methodology:** Employed an AI-assisted engineering approach to evaluate the efficacy, speed, and technical limitations of AI code generation in low-level mobile development.
* **Roadmap:** Building a modular touch-automation engine designed to execute complex, multi-point touchscreen scripts and custom macros.

## Touch scripts plan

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
    A -- touches --> B
    B -- scripts --> C
    D -- new step types --> B
    D -. "same names as -h" .-> E
    E -. "scripts" .-> B
    B -. "a script can run another script,<br/>loops can sit inside loops" .-> B
    classDef done fill:#e3f5e1,stroke:#2e9e44,stroke-width:2px,color:#111;
    class A,B,C,D done
```

Recorded touches and actions are the building blocks of scripts, and scripts are what the runner plays on the screen. Phase 5 lets scripts also be written as text, using the action names from the help screen.

### Phase 1: Record touches (built)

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

### Phase 2: Build scripts (built)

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
7. **+ Wait** adds a pause; **+ Script** adds another saved script as one step.
8. Long-press a step to change its value (wait time, loop count).
9. In the scripts list, long-press a script to rename, duplicate or delete it.
10. **Delete…** in the scripts list deletes several scripts at once: tick the ones to delete (or **Select all**), or choose **Delete all scripts**. One confirmation lists them and warns about scripts that run them. Recorded touches are kept.

Rules:

- No recursion: a script can only add scripts that can never lead back to it, so A → B → A is impossible.
- Every script has a time limit, from 1 second to 24 hours. There are no endless loops.
- Deleting a touch or a script that a script uses shows a warning; the step stays and is marked as missing.

### Phase 3: Run scripts (built)

The runner plays a script back on the screen, step by step, using the same touch method the auto clicker already uses.

1. Press **Run script** in the editor, or long-press a script in **Scripts** and choose **Run**. The app checks Shizuku and the overlay permission, then goes to the background.
2. A floating bubble counts down 3 seconds, so you can open the screen the script should run on. Tapping it during the countdown cancels the run.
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

### Phase 4: More actions (built)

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

### Phase 5: Write, import and export scripts (built)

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

### Checklist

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
- [ ] Test Phase 4 on a real phone
- [x] Phase 5: write scripts as text, with line-by-line errors
- [x] Phase 5: export to a file and import a file, confirming shell commands
- [x] Export several scripts to a folder (one file each) and import several files at once
- [ ] Test exporting and importing several files
- [x] Test Phase 5 on a real phone
- [x] Multi-touch: record and replay several fingers at once (pinch zoom)
- [x] Test multi-touch on a real phone
- [x] Turning the screen off stops a script run
- [x] Test the screen-off stop on a real phone
- [x] Privacy: no recording on the lock screen, touches and scripts left out of backups
- [x] Test that the lock screen is not recorded

### Decisions

- New scripts copy the recorded waits by default; a checkbox turns it off.
- Loops always have a fixed number of rounds; there is no "forever". The time limit caps every run.
- Scripts never run themselves, directly or through other scripts.
