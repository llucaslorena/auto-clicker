# Auto-clicker: the project in detail

This document is for anyone who has never seen the app. It explains what the app does, how to use each part, how the project was built, how it works inside, and why some things work the way they do. For a short overview and the install steps, see the [README](../README.md).

## Summary

- **What it is:** an Android app that touches the screen for you. It can repeat a tap forever, or play back touches you recorded, in an order you choose, with waits, repeats and reactions to what happens on the phone.
- **What it needs:** no root. It needs [Shizuku](https://shizuku.rikka.app/), a free app that lends other apps the rights a computer has over a phone connected with a cable (see [Words used here](#words-used-here)).
- **What you can do with it:**
  - record the touches you make in any app;
  - build **scripts** from them: lists of steps run from top to bottom;
  - use steps such as touches, waits, repeats (loops), other scripts, pressing keys, typing text, opening or closing apps, shell commands, photos and videos;
  - make a script react to things: a tap, a tap in an area, a volume button, a color on the screen, or several of these at once;
  - run a script with a countdown, a time limit and a floating Stop button, optionally with the screen dimmed;
  - write, export and import scripts as text files;
  - use the simple **Auto clicker**: floating targets that tap or swipe again and again until you stop them.
- **Status:** all 8 planned phases are built. What was tested on a real phone is in the [test checklist](#test-checklist). The next big step is the [design improvement plan](#design-improvement-plan).
- **New here?** Read [The idea](#the-idea), then follow the [tutorial](#tutorial-your-first-script). The same tutorial is in the app, under **Tutorial** on the first screen.

## Contents

1. [The idea](#the-idea)
2. [Tutorial: your first script](#tutorial-your-first-script)
3. [How to use it](#how-to-use-it)
4. [How it was built](#how-it-was-built)
5. [How it works inside](#how-it-works-inside)
6. [Limits and decisions](#limits-and-decisions)
7. [Test checklist](#test-checklist)
8. [Design improvement plan](#design-improvement-plan)
9. [Ideas and next steps](#ideas-and-next-steps)

## The idea

Many tasks on a phone are the same touches over and over: tapping a button many times, going through the same screens every day, waiting for something to show and then tapping it. An **auto-clicker** is an app that does those touches for you.

The simplest auto-clicker taps one spot at a fixed interval. This app has that too (the **Auto clicker** screen), but it goes further:

1. **Record:** you use your phone normally while the app writes down every touch: where it was, how long it was held, the path of a swipe.
2. **Build:** you put those touches into a **script**, with waits between them and repeats around them.
3. **Run:** the app plays the script back on the screen, in any app, as if your finger did it.

A script is a list of **steps**, run from top to bottom. A step can be a recorded touch, a wait, a loop that repeats the steps inside it, another script, an action (press a key, type text, open an app, take a photo…) or a block that reacts to something (a tap, a button, a color). Blocks can sit inside blocks, such as a loop inside a loop.

Example: open a screen with one tap, then tap at the top and at the bottom 3 times, then run another script that closes a popup.

```
touch 12            # opens the screen
wait 800            # 800 milliseconds
loop 3 {
  touch 15          # top
  wait 300
  touch 16          # bottom
  wait 300
}
run "Close popup"   # another saved script
```

The numbers after `touch` are the ids the app gives to recorded touches. This is the app's own text form for scripts; the same script can also be built with buttons in the editor.

### Words used here

| Word | Meaning |
| --- | --- |
| **Touch** | One recorded tap, long press, swipe or multi-finger gesture, with its position and timing. Each has an id number. |
| **Script** | A saved, named list of steps, with a time limit. |
| **Step** | One line of a script: a touch, a wait, a loop, an action, a condition block… |
| **Run** | Playing a script on the screen, from the first step to the last (or until it is stopped). |
| **Time limit** | The longest a run may last (1 second to 24 hours). Every script has one, so no run can go on forever. |
| **Condition** | Something the app can watch for during a run: a tap, a tap in an area, a volume button, a color at a point of the screen, or several of these at once. |
| **Floating bubble** | A small button drawn over other apps (an "overlay"), such as the red REC bubble while recording or the Stop bubble while running. Android calls the permission for this "Display over other apps". |
| **ADB** | Android Debug Bridge, the tool developers use to control a phone from a computer. `adb shell` opens a command line on the phone with the rights of the `shell` user. |
| **Shell command** | A command such as `input tap 500 800` (tap at x = 500, y = 800), run on the phone's command line. |
| **Root** | Full control of the phone, which most phones don't allow. This app does **not** need it. |
| **Shizuku** | A free app that, once started (with wireless debugging or a computer), lets other apps use the rights of the `shell` user, like ADB, without root. This app uses it to touch the screen, read touches and run commands. |

### The screens

The first screen of the app is a menu:

| Button | What it opens |
| --- | --- |
| **Scripts** | The list of your scripts, where you create, edit, run, export and import them. |
| **Touch Recorder** | Records the touches you make in any app and keeps the list. |
| **Auto clicker (repeat forever)** | Floating targets that tap a spot, or replay a swipe, again and again at a set interval until you stop them. No script needed. |
| **Tutorial** | A first script, step by step (the same as the [tutorial](#tutorial-your-first-script) below). |
| **Help** | Every step a script can use: what it does, how it works, its text form and an example. It opens with a short summary and a list of contents. |
| **Settings** | The countdown before a run, the dark screen and the camera window. |

### The phases

The project was built in 8 phases. Each one added a part, and each part feeds the script editor (phase 2) or the runner (phase 3):

```mermaid
flowchart LR
    A["<b>1 · Record touches</b><br/>Listens to every touch<br/>Saves the list of touches<br/><i>Built</i>"]
    B["<b>2 · Build scripts</b><br/>Pick touches, set waits<br/>Group steps into loops<br/><i>Built</i>"]
    C["<b>3 · Run scripts</b><br/>Plays steps in order<br/>Stops at the time limit<br/><i>Built</i>"]
    D["<b>4 · More actions</b><br/>Keys, typing, apps, shell<br/>Help screen<br/><i>Built</i>"]
    E["<b>5 · Text scripts</b><br/>Write scripts as text<br/>Import and export<br/><i>Built</i>"]
    F["<b>6 · Conditions</b><br/>A tap, an area,<br/>a button or a color<br/><i>Built</i>"]
    G["<b>7 · Photo and dark screen</b><br/>Take photos and videos<br/>Run with the screen dark<br/><i>Built</i>"]
    H["<b>8 · Control flow</b><br/>switch, while, on, and,<br/>stop and break<br/><i>Built</i>"]
    A -- touches --> B
    B -- scripts --> C
    D -- new step types --> B
    D -. "same names as Help" .-> E
    E -. "scripts" .-> B
    F -- new step types --> B
    G -- photo / video step --> B
    G -. "dark screen" .-> C
    F -. "conditions" .-> H
    H -- new step types --> B
    H -. "video follows a while" .-> G
    B -. "a script can run another script,<br/>loops can sit inside loops" .-> B
    classDef done fill:#e3f5e1,stroke:#2e9e44,stroke-width:2px,color:#111;
    class A,B,C,D,E,F,G,H done
```

## Tutorial: your first script

You will record two taps, repeat them 5 times, then make the script wait for a press of the volume-up button. It takes about 10 minutes. The same steps are in the app, under **Tutorial**.

**0. Before you start**
- Install the app (see the [README](../README.md)).
- Install **Shizuku** and start it, with wireless debugging (on the phone itself) or with `adb` from a computer. Shizuku's own app explains both. After the phone restarts, Shizuku has to be started again.
- Open this app. The first time something needs them, it asks you to allow Shizuku and "Display over other apps".

**1. Record two taps**
- On the first screen, tap **Touch Recorder**, then **● Start recording**.
- The app goes to the background and a red **REC** bubble appears. Open any app and tap two places, as you normally would.
- Tap the **REC** bubble to stop. The two touches are now in the list, each with an id number.
- Optional: long-press a touch to give it a name (e.g. "Open menu").

**2. Make a script**
- Back on the first screen, tap **Scripts**, then **+ New script**, and give it a name. The script editor opens.
- Tap **+ Touches** and tick both touches. Keep "Copy the recorded waits" ticked: you get three steps, touch, wait (the pause you made between the taps), touch.
- Set **Time limit (seconds)** to 60. A run always stops at its limit.

**3. Repeat them**
- Tap the three steps to select them (tap again to unselect), then tap **Loop** and enter 5. The three steps now sit inside a loop that repeats them 5 times.
- Select the last touch inside the loop, then **+ Control → Wait a time** → 500. New steps go right after the selected one, so each round now ends with a half-second pause.
- To move steps: **↑ Up** / **↓ Down** move them, **⇤ Out** takes them out of their loop, **⇥ In** puts them into the block just above.

**4. Run it**
- Tap **▶ Run script**. A bubble counts down from 3 (you can change this in **Settings**): use that time to open the app the taps are for.
- While it runs, the Stop bubble shows which step is playing and the time used. Tap it to stop at once.
- At the end, a message says how the run went.

**5. React to something (switch)**

A **switch** waits for one of several things to happen and runs the steps of the one that happened first.
- Tap the selected steps to unselect them all (with nothing selected, new steps go at the end), then **+ Control → Switch**.
- In **Wait up to**, type `10s`. Tap **+ Add a condition** → **Button** → volume up → OK, then OK again.
- Select the **◆ button VOLUME_UP** row, then **+ Action → Key** → **BACK**. The key step goes inside that condition.
- Run the script and press volume up within 10 s after the loop ends: the phone goes back, as if you had pressed Back.
- Long-press any row to change it. Long-press the switch to add more conditions or an **else** (steps that run when nothing happened in time).

**6. The same script as text**

In the editor, **✎ Edit as text** shows the script as text, roughly like this (the first wait is the one recorded between your taps):

```
# tap two spots five times
loop 5 {
  touch 1
  wait 640
  touch 2
  wait 500
}
switch within 10s {
  button VOLUME_UP {
    key BACK
  }
}
```

A line that starts with `#` is a **comment**: a note for you, kept with the script, that does nothing when it runs. (This one was added by hand; in the editor, **+ Control → Comment** adds one.) Scripts can be written like this from the start (**Scripts → ✎ Write**), saved to files and opened again. **Help** lists every step and its text form.

**7. Where next**
- [How to use it](#how-to-use-it) explains every part in detail.
- Try a `while` (repeat while a finger is down), an `on` handler (react at any moment), a color condition, or a photo step.
- Try the **Auto clicker** for a simple tap that repeats forever.

## How to use it

Each part of the app, one at a time. In the app, **Help** lists every step, how it works and its text form.

### Before anything: Shizuku and permissions

- **Shizuku** must be running. Without it the app can't touch the screen, read touches or run commands, and it says so when you start something.
- **Shizuku permission:** the first time, the app asks Shizuku for access; allow it.
- **Display over other apps:** needed for the floating bubbles and targets. The app opens Android's settings page for it when needed.
- **Camera and microphone:** only for photo and video steps, asked when you add one.

### Auto clicker (repeat forever)

The simplest tool: a floating target that taps a spot again and again, without any script.

1. On the first screen, tap **Auto clicker (repeat forever)**.
2. Set the **Click Interval** in milliseconds (1000 = once a second; at least 50) and pick a color for the target.
3. **Add Tap Clicker** puts a square target with a round hole over the screen. Drag it by its edges so the hole sits over the spot to tap.
4. Tap the **start** button on top of the target: it taps the center of the hole at the interval you set. Tap it again to stop. Long-press it to remove the target.
5. **Record & Add Swipe:** draw a swipe once on the screen; a small floating pill appears. Tap the pill to start or stop replaying that swipe, with its real timing, at the interval. Drag it to move it; long-press it to remove it.
6. You can add several targets and swipes at once, each with its own color. **Stop All Clickers** removes them all.

The targets stay on screen over other apps until you remove them.

### Record touches

The app listens to every touch on the screen, in any app, and keeps a saved list of them. It only listens, so the app under your finger still works normally.

1. On the first screen, tap **Touch Recorder**, then **● Start recording**.
2. The app checks that Shizuku is running and allowed, and that it may display over other apps.
3. The app goes to the background and a red **REC** bubble appears. Use the phone normally.
4. Each time a finger lifts, the touch is saved, sorted into a type:
    - **Tap**: a short press that does not move.
    - **Long press**: held 500 ms or more without moving.
    - **Swipe**: the finger moved; the path is kept.
    - **Multi-touch**: two or more fingers together, such as a pinch zoom or a two-finger swipe. One path is kept per finger, with the moments each finger went down and lifted.
5. Touches on the REC bubble itself are not saved.
6. Tap the REC bubble (or **Stop** in the notification) to finish. The list screen opens.

For privacy, touches made while the lock screen is showing (from screen off until just after unlocking) are never recorded, so a PIN can't be captured. Recorded touches and scripts are also left out of phone backups.

What is saved for each touch:

| Field | Meaning |
| --- | --- |
| Id | Number used to pick the touch in a script |
| Recording | Which recording session it belongs to |
| Type | Tap, long press, swipe or multi-touch |
| Start (x, y) | Where the finger went down, in screen pixels |
| End (x, y) | Where a swipe ended |
| Held for | How long the finger stayed down |
| Wait before | Time since the previous touch lifted |
| Path | Sampled swipe points (up to 100) |
| Fingers | Multi-touch only: one sampled path per finger |

In the list, tap a touch to see its details and the matching `input` shell command. Long-press a touch to rename it (e.g. "Open menu") or delete it, and long-press a recording to delete all its touches. **Delete…** deletes several or all touches at once. Names also show when you pick touches for a script. The list is kept when the app closes.

Limits:
- Up to 10 fingers.
- Touches on the notification shade, or on the auto clicker's targets, are recorded too.
- Positions in landscape have not yet been tested on a real phone.

### Build scripts

A script is a named, saved list of steps with a time limit. Steps don't copy touches: a step points to a touch by its id, so the same touch can be used in many scripts. Every change in the editor is saved at once.

The basic steps:

| Step | Settings | What it does |
| --- | --- | --- |
| Touch | Touch id | Performs one recorded tap, long press, swipe or multi-touch |
| Wait | 1 ms to 1 hour | Pauses before the next step |
| Loop | 1 to 10,000 times | Repeats the steps inside it |
| Run script | Script name | Runs another saved script, then continues |
| Comment | A text | A note for you, shown as a gray `# …` row. It does nothing when the script runs. |

Actions, conditions and control steps are described in the next sections.

1. On the first screen, tap **Scripts**, then **+ New script**, and give it a name.
2. Set the **time limit** in seconds (default 60). Next to it, the editor shows the estimated run time, in red when the script would take longer than its limit.
3. Tap **+ Touches** and tick the recorded touches you want. **Copy the recorded waits** (on by default) adds, before each touch, a wait equal to the real pause you made.
4. **Selecting:** tap steps to select them, tap again to unselect. New steps go after the last selected step, or at the end when nothing is selected.
5. **Moving:**
    - **↑ Up / ↓ Down** move the selected steps. At the edge of a loop, a step enters or leaves the loop.
    - **⇤ Out** (like shift+tab in a code editor) takes the selected steps one level out of their block (loop, while, `on` handler or switch condition). Steps at the very start of the block go just before it; any others go just after it. Press it again to go out one more level.
    - **⇥ In** (like tab) puts the selected steps at the end of the block right above them.
6. **Loops:** select steps that are next to each other at the same level and tap **Loop**, then set how many times it repeats. A loop can go inside another loop. **Unloop** takes the steps back out.
7. **Other steps:** **+ Control → Wait a time** adds a pause; **+ Control → Comment** adds a note; **+ Script** adds another saved script as one step; **+ Action** and **+ Control** add the steps described below.
8. **Changing a step:** long-press it (e.g. a wait time or a loop count). **Delete** removes the selected steps.
9. **In the scripts list:** long-press a script to run, rename, duplicate, edit as text, export or delete it. **Delete…** deletes several scripts at once (or all of them); one confirmation lists them and warns about other scripts that run them. Recorded touches are kept.

Rules:

- **No recursion:** a script can only add scripts that can never lead back to it, so A runs B runs A is impossible.
- **Always a time limit,** from 1 second to 24 hours.
- **Missing parts:** deleting a touch or a script that a script uses shows a warning first. The step stays, is shown as missing, and is skipped when running.
- **Steps in the wrong place** (such as a `break` outside any loop) are shown in red; long-press one to see why.

### Run scripts

1. Tap **▶ Run script** in the editor, or long-press a script in **Scripts** and choose **Run**. The app checks Shizuku and the overlay permission, then goes to the background.
2. A floating bubble counts down (3 seconds by default; 0 to 60 in **Settings**), so you can open the screen the script should run on. Tapping the bubble during the countdown cancels the run. The screen stays on for the whole run, so long waits don't let it turn off.
3. The steps play from top to bottom:
    - **Touch:** performed at its recorded position; long presses and swipes follow their recorded path and timing.
    - **Wait:** pauses for the set time.
    - **Loop:** runs its inner steps the set number of times, then moves on. An inner loop finishes all its rounds before the outer loop starts its next round.
    - **Run script:** runs that script's steps, then comes back and continues.
4. While it runs, the bubble shows where the script is (for example "loop 2/3 › step 4/4"), the time used against the limit, and the number of touches.
5. **Stopping:** tap the bubble (or **Stop** in the notification) to end the run at once, even in the middle of a wait. Turning the screen off with the power button stops it too, unless the script itself pressed `key SLEEP` or `key POWER`. The run also ends by itself at the time limit.
6. A message at the end says how the run ended, and lists any problems (skipped steps, failed actions).

Details:

- The run uses the touches and scripts as they were saved when it started; editing during a run doesn't change it.
- A script touch that lands on the Stop bubble is ignored, so it never stops the run. Drag the bubble away from the spots the script touches.
- Only one script runs at a time.

### Actions: keys, text, apps and shell commands

Besides touches, a script can press keys, type text, open and close apps, and run shell commands. In the editor, tap **+ Action**.

| Action | Text form | What it does | Same as (ADB) |
| --- | --- | --- | --- |
| Key | `key BACK` | Presses a key or button: Home, Back, Recents, Enter, Delete, arrows, volume, media keys, wake/sleep, screenshot and more | `input keyevent KEYCODE_BACK` |
| Type text | `type "hello world"` | Types into the text field that is active (keyboard characters only, no emoji) | `input text 'hello%sworld'` |
| Open app | `open com.whatsapp` | Opens an app, chosen from a list of installed apps or typed as a package name | `monkey -p com.whatsapp -c android.intent.category.LAUNCHER 1` |
| Close app | `close com.whatsapp` | Force-stops an app, so the next open starts fresh | `am force-stop com.whatsapp` |
| Shell command | `shell "cmd statusbar expand-notifications"` | Advanced: runs any command through Shizuku and waits for it | (the command itself) |

- The time limit still applies: a slow action is stopped when the limit is reached.
- Problems, such as an app that isn't installed or a failing command, are listed in the message at the end of the run.
- Shell commands run with shell rights **without asking**. The app warns about this when you add one. If you can, test a command first from a computer with `adb shell <command>`.
- **Help** (on the first screen, **+ Action → ? Help** in the editor, or the **Help** button of the text screen) lists every step a script can use. It is generated from the same list the app uses, so it is always up to date:
  - it opens with **In short**, a summary of how scripts work, and **Contents**, one line per section (Basics, Actions, Conditions, Control, Script settings in text, Key names, Camera ids on this phone, Notes). Tap a line to jump to it; **↑ Top** goes back up;
  - each entry shows what it does, its text form, an example and, for actions, the matching ADB command;
  - **ⓘ How it works ▸** opens the entry's details and limits (for example, that a while is checked only at the start of each round). Tap it again to close them.

### Write scripts as text; import and export

Scripts can also be written as plain text, with exactly the lines shown in Help:

```
name "Open and farm"
limit 2m
# open the game and wait for it to load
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

1. **Scripts → ✎ Write** starts a new script as text. To see a saved script as text, long-press it → **Edit as text**, or tap **✎ Edit as text** in the editor.
2. **The text box** helps while you type:
    - **line numbers** on the left, and **colors**: step words in blue, texts in quotes in green, numbers and times in orange, comments in gray;
    - **the check runs by itself** a moment after you stop typing. Every problem is listed above the text with its line, e.g. `line 7: unknown key VOLUMEUP`; **tap a problem** to jump to that line. When there are none it shows "✓ OK" with the number of steps and the estimated time;
    - **auto-indent:** Enter keeps the indent of the line above, and after a `{` it indents one more level and writes the closing `}` below. Typing `}` on an empty line moves it back one level;
    - **the symbol bar** above the keyboard: `{` `}` `"` `#`, **⇥** / **⇤** (indent or outdent the cursor's line, or every selected line), **↶ undo** and **↷ redo**;
    - **Tidy** rewrites the whole text with the standard layout and indents (only when there are no problems). It can be undone.
3. **Save** checks once more and stores it as a normal script, with the same rules as in the editor. Nothing is saved until the text is correct.
4. **Export:** long-press a script → **Export file** saves it as a `.txt` file (Downloads, Drive, …). **⤒ Export…** saves several scripts at once, one file each, into a folder you choose; scripts that they run are exported too, so the files work on another phone.
5. **Import:** **⤓ Import** opens one or more files (long-press to select more than one). They are checked together, so one file can run a script from another. Nothing is imported if any file has a problem. Otherwise a summary lists the scripts, renames any whose name is already used (e.g. "Farm (imported)"), and asks before saving.
6. **Shell commands are always shown before saving,** for imported files and for new shell commands typed in, because they run without asking.

Text rules:

| Line | Meaning |
| --- | --- |
| `name "…"` | Script name (optional) |
| `limit 90` / `limit 90s` / `limit 5m` / `limit 1h` | Time limit (optional, default 60 s) |
| `wait 500` / `wait 2s` / `wait 1m` | Wait; a plain number is milliseconds |
| `# …` on a line of its own | A **comment**, kept with the script: it shows in the editor as a gray row and comes back in the text. It does nothing when the script runs. |
| `touch 12   # …` | A `#` after a step on the same line is a note that is **not** kept (the app writes the touch names this way). |

- Line breaks and spaces don't matter (`loop 3 { touch 15  wait 300 }` works), but each value must be on the same line as its word.
- Texts go in double quotes; write `\"` for a quote inside. Curly quotes from phone keyboards also work.
- `touch <id>` points to touches recorded on this phone. On another phone the ids point to nothing (or to other touches): those steps are warned about and skipped.
- `run "<name>"` finds the script by name: first among the files imported together, then among the saved scripts.

### Conditions

A condition is something the app watches for during a run. Conditions are used inside the control steps of the next section (`switch`, `while`, `on`).

| Condition | Text | Happens when | In a `while` it means |
| --- | --- | --- | --- |
| Tap | `tap` | You tap anywhere | A finger is on the screen |
| Tap in an area | `tap in <left> <top> <right> <bottom>` | A tap starts inside that rectangle (screen pixels) | A finger is held inside it |
| Button | `button VOLUME_UP` (or `VOLUME_DOWN`) | You press that button | The button is held down |
| Color | `color <x> <y> <RRGGBB> [tolerance <0-255>]` | The pixel at x, y shows that color | The color is shown now |
| And | `<condition> and <condition> …` | All of them hold at the same time | All of them hold now |
| Always | `1` | (only in a `while`) | Always true |
| Not | `not <condition>` | (only in a `while`) | The condition is not true |

- **Only listening:** your tap still reaches the app under it, and the button still changes the volume. The script's own touches never count as your tap, and neither do taps on the Stop bubble.
- **Colors:** `RRGGBB` is the color in hex (e.g. `33CC66`). The tolerance is how far each of red, green and blue may differ (default 30). The color is checked with a screenshot about once every 1.2 s, so it must stay on screen for 1 to 1.5 s (see [Limits and decisions](#a-color-must-stay-on-screen-for-about-1-to-15-seconds)).
- **And:** each tap needs its own finger, so `tap and tap` means two fingers at once and `tap in A and tap in B` one finger in each area. `button VOLUME_DOWN and button VOLUME_UP` means both buttons pressed together. It happens the moment the last part joins while the others are still held.
- **Pick on screen:** in the editor, the area, the point and its color can be picked on the real screen. The editor goes to the background and a floating button waits while you open the screen you want; tap it, then tap the point (or drag the area) on a see-through layer. The editor comes back with the values filled in. A color can also be chosen from a grid.
- **Changing a condition:** long-press its row (or tap **Change** in the switch screen). The app first asks which kind of condition, with the current one marked ✓; picking the same kind keeps its values.

### Control flow: switch, while, on, stop and break

These steps decide what runs and when, like `if`, `while` and event handlers in a programming language. Add them with **+ Control** in the editor, or write them as text:

```
on button VOLUME_DOWN { key HOME  stop }   # at any moment: go home and end the run

switch within 30s {                         # wait up to 30 s for the FIRST of these
  tap in 0 0 500 500 { key BACK }
  button VOLUME_UP   { run "Other" }
  color 540 1200 33CC66 tolerance 10 { stop }
  else { type "nothing happened" }          # none of them in 30 s
}
wait 2s                                     # a plain pause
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
| Switch | `switch within <time> { <condition> { … } … else { … } }` | Watches all its conditions at once and runs the steps of the first one that happens. If none happens in time it runs `else`, or just goes on when there is no else. Without `within …` it waits as long as the time limit allows. One condition plus else works as an "if". |
| Wait | `wait <time>` | A plain pause. (Inside the app it is a switch with no conditions.) |
| While | `while [not] <condition \| 1> [for <time>] { … }` | Repeats its steps while the condition holds, **checked at the start of each round only** (see below). `1` is always true, so `while 1` repeats until a `break`, a `stop` or the time limit. `for 30s` ends it after that time, even in the middle of a round. |
| On | `on <condition> { … }` | A handler, at the top of a script. Whenever the condition happens, the step in progress is interrupted, the handler's steps run, then the script goes on by restarting that step. |
| Stop | `stop` | Ends the run. |
| Break | `break` | Leaves the loop or while it is in. Inside `on`: leaves the loop the script is in at that moment. |

In the editor:

- **+ Control → Switch** opens the switch screen. The same screen opens when you long-press a switch:
  - **Wait up to:** `30`, `30s`, `500ms` or `2m`; empty means as long as the time limit allows;
  - **the list of conditions:** tap one to change or remove it; **+ Add a condition** adds one more, as many times as you like;
  - **else:** tick it to add steps that run when nothing happened in time;
  - a switch with no conditions just waits, then runs else if it is ticked.
- Each condition of a switch is a row starting with ◆. Select it and add steps: they go inside that condition.
- **+ Control → Wait a time** is a quick box in milliseconds.
- ↑ / ↓ move steps into and out of a switch's conditions, like loops. The conditions themselves move only inside their switch, and else stays last.
- **+ Control → While** (or a long-press on a while) shows the same explanation and a field **Repeat for at most** (`30s`, `2m`; empty means until the condition stops being true).
- **Time limit:** it caps everything, so a `while 1` or a switch that never fires still ends at the limit. In the estimate, a while counts its `for` time, or "up to the limit" without one, and a switch counts its whole time plus its longest branch.

**A while is checked at the start of each round only.** Once a round has started, it always runs to its end. For example:

```
while tap {
  photo 0
  wait 5s
}
```

You put a finger down, the round starts: a photo, then 5 s of waiting. If you lift the finger during the wait, the wait still finishes; only then does the while check again, see no finger, and end. So it can go on for up to 5 s after you let go. To react faster, keep the rounds short (`wait 1s` instead of `wait 5s`), or give the while a `for` time. A video can stop at once: see `follow` under [Photo and video](#photo-and-video).

### Photo and video

**Photo** (**+ Action → Take a photo**, or `photo <camera> [zoom 2x] [flash off|on|auto]`):

1. Pick the camera from the list this phone offers, e.g. "Back · 29 mm (camera 0)" or "Front". Some phones also offer the separate lenses of a multi-lens camera, written `camera:lens`, e.g. `photo 0:4`. The ids of your phone are at the end of the Help screen.
2. Choose the zoom (1x to 10x, digital; if the camera allows less, it uses its maximum and the end-of-run message says so) and the flash: off, on or auto.
3. When the step runs, a camera window shows for about 2 seconds (Android only lets visible apps use the camera; see **Camera window** in [Settings](#settings)). Focus and exposure settle, and the photo is saved to the Gallery in **Pictures/AutoClicker**.
4. The app asks for the camera permission the first time you add a photo step.

**Video** (**+ Action → Record a video**, or `video <camera> <time> [zoom 2x] [light on] [mute] [follow]`, e.g. `video 0 30s zoom 2x light on`):

1. Pick the camera and zoom like for a photo, then the length (1 s to 1 h), the light (the flash stays on while recording) and the sound.
2. The camera window records for that time, then the video (Full HD MP4) is saved to the Gallery in **Movies/AutoClicker**. The run waits for it, and the run-time estimate counts it.
3. If the time limit comes first, the video is cut short and still saved; pressing Stop also saves what was recorded.
4. Sound needs the microphone permission, asked when you choose sound. Without it the video is silent and the end-of-run message says so.
5. **Record only while something holds:** put the video inside a `while` and tick **Stop when the while around it stops being true** (written `follow`). It is ticked by default when you add a video inside a while. The video then stops **at once** when the while's condition stops being true (or at the while's `for` time), without waiting for the round to end. Its length is then the longest it records:
   - `while tap { video 0 60s follow  break }` records while a finger is down and stops when you lift it. If no finger is down at the start, nothing is recorded. The `break` makes it one video; without it, the next finger starts a new one.
   - To wait for the finger first: `while not tap { }` just before it.
   - It works with any condition, e.g. `while button VOLUME_UP { video 1 5m follow  break }` records while you hold volume up. If you let go while the camera is still starting, a clip of about 1 s is kept.
   - Outside a while, `follow` does nothing, and the editor shows the step in red.
   - **Older scripts** written `video 0 60s while tap` or `video 0 60s when tap` are converted to these forms when they are opened, with a note.

### Settings

On the first screen, **Settings** holds:

- **Start delay:** seconds of countdown before a script starts, 0 to 60, default 3.
- **Dark screen while running:** every run lowers the brightness to the minimum and covers the screen with a dark layer that touches pass through. Android only lets touches pass through another app's layer when it is at most 80% dark, so the screen is very dim rather than fully black. Your brightness comes back when the run ends, even if it is stopped, and again on the next run if the app was closed in the middle of one. The Stop bubble stays on top.
- **Camera window** for photo and video steps:
  - **Small** (default): a tiny preview in the bottom-right corner. It is not really hidden: Android only lets an app use the camera while one of its windows is visible, so the window is only made as small as possible. Taps on the rest of the screen still reach the app below.
  - **Full screen:** the preview fills the screen, without stretching, so you see what is being shot. While it shows, the screen under it can't be touched. That is about 2 s for a photo and the whole length of a video, so script taps during a video land on the camera window.

## How it was built

The project started as a plain auto clicker (the **Auto clicker** screen of today) and grew, one phase at a time, into a small scripting engine for the touchscreen. Most of the code was written with an AI assistant (Claude Code), step by step: each phase was first planned, then built, then tested on a real phone (a POCO M8 5G running Android 16 / HyperOS) before the next one started. The commit history follows the same order.

### Before the phases: the auto clicker (September to October 2026)

- A floating target you drag over the spot to tap, with a start/stop button and an interval setting.
- Several targets at once.
- **Fast touches without root:** touches were first sent with `input tap` shell commands, which take a moment each. Then the app learned to call Android's input service directly (`IInputManager.injectInputEvent`), through Shizuku, with the shell user's rights. That is much faster, and it is still the main way every touch, key and text is sent. The shell commands stay as a backup.
- Swipe targets: record a swipe once and replay it with its real timing.

### Phase 1: record touches (December 2026)

- **Goal:** record the touches you make in any app, without getting in their way.
- **First problem:** an Android app can't see touches made in other apps. The answer was to read the touchscreen's raw events through Shizuku, the way the `getevent` tool does, so the touch still reaches the app under your finger.
- **Second problem:** `getevent`'s text output arrives in bursts when another program reads it, so touches came in late. The recorder now reads the touchscreen device file in binary with `cat` and decodes the Linux `input_event` records itself (24 bytes each on 64-bit phones, 16 on 32-bit ones).
- **Mapping:** raw touchscreen units are turned into screen pixels for the current rotation.
- **Sorting:** each touch is sorted into tap, long press or swipe.

### Phase 2: build scripts

- **Scripts:** named lists of steps (touches, waits, loops, other scripts), each with a required time limit.
- **No recursion:** the main rule, chosen from the start, is that a script can never run itself, even through other scripts. Together with the time limit, this keeps every run finite.
- **Pure, tested logic:** the tree editing (moving steps in and out of loops, the run-time estimate, the recursion check) is plain Kotlin with unit tests, separate from the screens.

### Phase 3: run scripts

- **Runner:** plays the steps with the same fast touch method, shows a floating bubble with the progress, and stops at the time limit or when you tap the bubble.
- **Testable timing:** the runner is plain Kotlin too, tested with a fake clock.

### Phase 4: more actions

- **New actions:** keys, typing text, opening and closing apps, and shell commands.
- **One source of truth:** a single catalog lists every action, its text form and its help. The help screen is generated from it, so it can't go out of date.
- **A bug on the phone:** actions "did nothing". Asking a shell command for its result with `exitValue()` behaves differently through Shizuku. The fix waits with `alive()` instead, and actions worked.

### Phase 5: text scripts, import and export

- **Text form:** scripts can be written as text using the same words as the help screen, with every error reported by line number.
- **Files:** scripts can be exported to files and imported back.
- **Shell safety:** shell commands in an imported file are always shown and confirmed before saving.

### Between phases 5 and 6: hardening

- **A security review found four things to fix:**
  1. The app used to change the phone's global `hidden_api_policy` setting to reach Android's hidden functions. That weakened every app on the phone, so now only this app's process gets that access (with the HiddenApiBypass library).
  2. Touches on the lock screen could be recorded, which could capture a PIN. They are skipped now.
  3. Touches and scripts went into phone backups. They are left out now.
  4. Typed text and shell output appeared in the system logs. They don't anymore.
- **Multi-touch:** several fingers at once, such as a pinch zoom. Every finger is followed and replayed as one gesture.
- **Script management:** deleting several scripts at once; exporting several scripts to a folder and importing several files at once.
- **Calls only:** a script made only of calls to other scripts counts as valid.
- **Screen off:** turning the screen off stops a run.

### Phase 6: conditions

- **What it added:** waiting for a tap, a tap in an area, a volume button or a color on the screen, with a maximum time.
- **Taps and buttons:** read from the raw input devices, like the recorder. The app only listens.
- **Colors:** read from a screenshot (`screencap`).
- **Picking on screen:** a see-through layer to pick the point, the color or the area on the real screen.
- At first this was a single "wait for …" step. Phase 8 replaced it with the switch.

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
- **Also built:** the dark screen, the start delay setting, and deleting several touches at once.

### Phase 8: control flow

- **Why:** "wait for X, else continue or stop" was too limited.
- **The new design,** inspired by programming languages:
  - **switch:** one structure that waits for the first of several conditions, with an optional else; an "if" is a switch with one condition, and a plain wait is a switch with none;
  - **while:** repeats while a condition holds;
  - **on:** handlers that react at any moment;
  - **stop** and **break**.
- **Older scripts** are converted when the app opens them: each "wait for" becomes a switch whose else stops the run (no else if it was set to continue). Old text files with `wait for <condition> [max <time>] [else continue]` still open the same way.
- **Later additions:**
  - `and`, for things at the same time (both volume buttons, two fingers);
  - videos that record only while a condition holds (later: inside a while, with `follow`);
  - pickers that show the area, the point and a grid of colors;
  - a timer on the Stop bubble;
  - ⇤ Out / ⇥ In in the editor, one screen for the switch, and the camera window setting;
  - a menu as the first screen, with the auto clicker as one of its tools, and the tutorial;
  - a better text editor (live check, line numbers, colors, auto-indent, symbol bar, undo, Tidy) and comments that are kept;
  - a clearer Help screen, with a summary, contents and "How it works" notes;
  - `while … for <time>`, and videos that follow their while instead of having their own condition.

## How it works inside

A short map of the code (package `com.example.autob1`), for readers who want to look at it. The full architecture notes for developers are in [CLAUDE.md](../CLAUDE.md).

- **Shizuku** gives the app the rights of the `shell` user (like `adb shell`), without root. Everything that needs more than a normal app can do goes through it.
- **Sending touches, keys and text:** `InputInjector` calls Android's hidden input function `IInputManager.injectInputEvent` through Shizuku. `HiddenApiBypass` lets only this app's process use hidden functions. If that is not available, a long-lived Shizuku shell runs `input tap` / `input swipe` commands instead (slower, and only one finger).
- **Reading touches and buttons:**
  - `TouchscreenProbe` / `KeyDeviceProbe` find the input devices with `getevent -pl`.
  - `RawTouchReader` / `RawInputReader` read `/dev/input/eventN` in binary.
  - `MultiTouchTracker` follows every finger (Linux multi-touch protocol B).
  - The app only listens, so input still reaches its target.
- **Scripts:**
  - `Script` / `Step` / `Condition` are the data model.
  - `ScriptTree` edits and checks the tree of steps.
  - `ScriptText` reads and writes the text form.
  - `ScriptStore` saves scripts as JSON.
  - `ScriptRunner` plays them.
  - All of these are plain Kotlin with unit tests.
- **During a run:**
  - `ScriptRunnerService` owns the Stop bubble.
  - `ConditionWatcher` watches taps, buttons and colors.
  - `ActionPlayer` runs actions.
  - `CameraActivity` takes photos and videos.
  - `DarkScreen` dims the screen.
- **Colors:** `ScreenColor` reads one pixel through `screencap | tail -c … | head -c 4`, without saving a screenshot.
- **Camera:** Camera2 takes the photos and `MediaRecorder` records video; files are saved through MediaStore (the Gallery). The camera runs in a small window of its own, because Android only lets a visible app use the camera.
- **Screens:** `MainActivity` is the menu; `ClickerActivity` and `ClickerService` are the auto clicker; `TutorialActivity` is the in-app tutorial.

## Limits and decisions

Things that work the way they do on purpose, with the reason for each.

### A color must stay on screen for about 1 to 1.5 seconds

A color condition does not watch the screen continuously:

- **One check is one screenshot:** each check takes a full screenshot with `screencap` through Shizuku and reads one pixel from it. On the test phone one screenshot takes about 1 second (the screen is about 10 MB of pixels), and the app pauses 0.15 s between checks.
- **What that means:** the app sees the screen roughly once every 1.2 seconds. A color that appears and disappears between two screenshots is missed. For example, moving a colored object quickly over the point did not fire the action.
- **What works well:** things that stay on screen for a while, such as a button that appears, a popup, or a loading screen that ends.
- **What doesn't work:** anything that only flashes past.

### Why the faster way (screen recording) was not built

Android can stream the screen to an app (MediaProjection, the system behind screen recording). With it, the app could look at a fresh image many times a second and catch a color change within about 0.05–0.1 s. It was deliberately not built, for two reasons:

- **Privacy and consent:**
  - Recording the whole screen all the time is more power than an auto-clicker should have.
  - Android asks for screen-capture consent for good reason, and the screen-sharing icon would stay in the status bar for the whole run.
  - Shizuku could grant the consent automatically, but HyperOS may still show the prompt, and silently capturing the screen is not something this app should do.
- **Battery and simplicity:**
  - Capturing images continuously costs battery, and it adds a fragile permission flow that can differ from phone to phone.
  - The slow, simple screenshot is enough for the colors scripts actually wait for, which usually stay on screen for more than 1–2 seconds.

If a real use ever needs fast colors, this stays possible; see [Ideas and next steps](#ideas-and-next-steps).

### Other limits

- **Volume buttons still change the volume.** The app only listens to the buttons; it never blocks them.
- **Listening starts during the countdown:** finding and opening the touchscreen and the buttons takes up to about a second. So that the first tap of a run is not missed, the app starts listening during the countdown, for every condition the script (and the scripts it runs) uses. With a 0 s start delay, the run waits up to 1.5 s for this before its first step.
- **Your touches, not the script's:**
  - The script's own touches never trigger its tap conditions, and neither do taps on the Stop bubble.
  - A single `tap` condition happens when the finger lifts. Inside an `and`, a tap counts while the finger is down, because all the parts must hold at the same time.
- **The camera needs a visible window:**
  - That is why a camera window opens, small in the corner or full screen, as chosen in Settings. It can't be hidden completely.
  - Photos and videos can't be taken with the screen off or locked; the step then ends after 3 s with a message.
  - The camera is opened up to 3 times before giving up.
- **The dark screen is at most 80% dark.** Android only lets touches pass through another app's window when that window is at most 80% opaque. The screen is very dim, not fully black.
- **Volume keys:**
  - When nothing is playing and the volume slider isn't showing, Android's first volume press only shows the slider; it doesn't change the volume. This is Android's own behavior.
  - The next presses, while the slider is still showing, do change it. That is why a single `key VOLUME_UP` seems to do nothing, while a loop of them works.
  - The step stays a real button press, so apps that use the volume buttons still receive it.
  - To change the volume from one step, press twice (`loop 2 { key VOLUME_UP }`), or play media first.
  - The editor marks volume key steps with ⓘ; long-press one for this explanation.
- **A while is checked at the start of each round only,** so a round that has started always finishes (see [Control flow](#control-flow-switch-while-on-stop-and-break)). Keep rounds short, or use `for <time>`, for a quick reaction; a `follow` video stops at once.
- **Comments after a step are not kept.** Only a `#` at the start of a line is saved with the script.
- **Multi-touch replay needs the fast method.** The backup shell commands can only move one finger, so they replay the first finger alone.
- **Only one script runs at a time.**

### Design decisions

- **No recursion:** a script can never run itself, directly or through other scripts.
- **Every script has a time limit,** from 1 s to 24 h. Loops have a fixed number of rounds, and even `while 1` ends at the limit. There are no endless runs. (Only the Auto clicker repeats until you stop it.)
- **New scripts copy the recorded waits** by default; a checkbox turns it off.
- **Control flow is one structure, `switch`:**
  - it is written with `within` for its time;
  - when nothing happens and there is no else, the script just goes on;
  - an `on` handler interrupts the step in progress, runs, and then restarts that step.
- **The phone's global `hidden_api_policy` setting is never changed:** it would weaken every app on the phone. Only this app's process gets access to hidden functions.
- **Shell commands are always shown before saving** an imported or edited script, because they run with shell rights without asking.

## Test checklist

Each feature has a line, ticked when it is built. Lines that start with **Test** are ticked only after the test passed on a real phone.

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
- [x] Phase 4: Help screen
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
- [x] Phase 6: wait for a tap, a tap in an area, a button or a color, with a maximum time
- [x] Phase 6: pick the area or the point and its color on the real screen
- [ ] Test Phase 6 on a real phone
- [x] Phase 7: photo action with a chosen lens, zoom and flash, saved to the Gallery
- [x] Phase 7: video action with length, zoom, light and sound, saved to the Gallery
- [x] Phase 7: dark screen while running
- [ ] Test Phase 7 on a real phone
- [x] Phase 8: switch with several conditions and else; a wait is a switch without conditions
- [x] Phase 8: while (with not and 1), on handlers, stop and break
- [x] Phase 8: older wait and wait-for steps and files converted
- [ ] Test Phase 8 on a real phone
- [x] Conditions joined with and (both buttons, several fingers at once)
- [x] Video that records while or when a condition holds (now: `follow` inside a while)
- [ ] Test and-conditions and the video hold on a real phone
- [x] Editor: ⇤ Out and ⇥ In for the selected steps
- [x] Volume keys marked with ⓘ and a note on why the first press may only show the slider
- [x] Settings: camera window small in the corner or full screen
- [x] One switch screen (time, conditions, else); a switch may have no conditions
- [x] Tap and button readers start during the countdown, so the first tap counts
- [x] Change a condition: pick its kind first, the current one marked
- [ ] Test Out / In, the volume note, the camera window, the switch screen, the first tap and Change on a real phone
- [x] The menu is the first screen; the auto clicker is one of its options
- [x] Tutorial in the app and in this document
- [ ] Test the menu, the auto clicker screen and the tutorial on a real phone
- [x] Text editor: live check with tap-to-jump, line numbers, colors, auto-indent and closing `}`, symbol bar, ⇥ / ⇤, undo / redo, Tidy
- [x] Comments kept with the script (`#` at the start of a line; + Control → Comment)
- [x] Help: one name, a summary, contents and ⓘ How it works on each entry
- [x] While: `for <time>`, and the start-of-round check explained
- [x] Video `follow`: stops when its while stops being true; old `video … while/when` converted
- [ ] Test the text editor, comments, Help, `while … for` and `follow` videos on a real phone

## Design improvement plan

The app works, but it doesn't look good. This is the plan to improve its design; nothing of it is built yet.

### Where it stands today

- **No layouts or components:** every screen is built in code from plain buttons, text and chains of pop-up dialogs.
- **No shared theme:** colors, sizes and spacing are chosen screen by screen.
- **No icons:** text symbols (⑂ ◆ ↻ ⚡ ■) stand in for them.
- **The script editor** is a flat list with indentation, and steps move with ↑ / ↓ buttons.
- **Permissions** are asked for with short pop-up messages.

### Goals

- **One look:** consistent everywhere (Material 3, Google's design system for Android), in light and dark mode.
- **Navigation:** clear, with fewer dialogs inside dialogs.
- **Script trees:** easy to read, with blocks you can see at a glance.
- **Comfort:** good touch target sizes, contrast and screen-reader support.

### Steps (each one a small phase of its own)

1. **A small design system in code:**
   - a Material 3 theme with the app's colors (and the phone's dynamic colors);
   - a type scale and spacing in dp;
   - helper functions for the common pieces (card, section title, primary and secondary button, list row), so every screen uses the same parts.
2. **First screen:**
   - a top bar;
   - cards with icons instead of the plain buttons of the menu;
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
6. **Floating parts:** the auto clicker's targets, the REC and Stop bubbles and the screen-picker bar restyled to match.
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
- **Running without Shizuku:** an accessibility service could send touches without Shizuku (but can't read raw touches or run shell commands), or root could replace Shizuku on rooted phones.
- **The [design improvement plan](#design-improvement-plan).**
