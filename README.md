# auto-clicker

An Android app that automates the touchscreen without root. It records the touches you make, turns them into scripts with loops, waits and conditions, and plays them back on the screen. It uses [Shizuku](https://shizuku.rikka.app/) to borrow the rights of `adb shell`.

The project is also an experiment in **AI-assisted engineering**: it was built phase by phase with an AI coding assistant, to see how fast and how far AI-generated code can go in low-level Android work. The full story, the how-to and the design decisions are in **[docs/PROJECT.md](docs/PROJECT.md)**.

## Features

- **Floating auto clicker:** tap targets and recorded swipes that repeat at a set interval.
- **Touch recorder:** records the taps, long presses, swipes and multi-finger gestures (pinch zoom) you make in any app, without blocking them.
- **Scripts:** recorded touches, waits, loops and other scripts, with a time limit on every run. A script can never run itself.
- **Actions:** press keys, type text, open and close apps, run shell commands, take photos and record videos.
- **Control flow:**
  - `switch` waits for the first of several things (a tap, a tap in an area, a volume button, a color on the screen) and branches;
  - `while` repeats, and `on` reacts at any moment;
  - `and` combines things that happen at the same time.
- **Text scripts:** write scripts as text, with errors reported by line, and export or import them as files.
- **Dark screen:** keeps the screen dim while a script runs.

## Example

```
name "Like and go back"
limit 2m
on button VOLUME_DOWN { stop }            # press volume down to end the run
open com.example.app
wait 3s
loop 5 {
  touch 12                                # a recorded touch
  switch within 10s {
    color 540 1200 33CC66 { key BACK }    # the pixel turned green
    else { touch 15 }
  }
}
```

## Technologies

| What | Why |
| --- | --- |
| Kotlin, Android SDK (min 26, target 37), AGP 9, Gradle 9.4 | The app itself. The UI is built in code, with no XML layouts. |
| [Shizuku](https://shizuku.rikka.app/) | Runs commands and system calls as the `shell` user (like `adb shell`), with no root. |
| `IInputManager.injectInputEvent` + [HiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) | Fast touches, keys and text, sent straight to Android's input service. Hidden-API access is opened for this app's process only. |
| Linux input events (`getevent -pl`, `/dev/input/eventN` read in binary) | Recording touches and watching for taps and buttons, while the touch still reaches the app under your finger. |
| `screencap` | Reading the color of a pixel. |
| Camera2, MediaRecorder, MediaStore | Photos and videos saved to the Gallery. |
| Kotlin coroutines | Running scripts, timers and input readers without freezing the app. |
| JUnit | Unit tests for the script logic: tree editing, text parsing, the runner with a fake clock, multi-touch. |

## Install on a phone

The app is built from source for now.

### 1. On the phone

1. **Shizuku:** install [Shizuku](https://shizuku.rikka.app/download/) and start it. On Android 11 and newer, use wireless debugging (follow the steps in the Shizuku app). Or connect the phone to a computer and run:
   ```
   adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
   ```
   Shizuku has to be started again after each phone restart.
2. **Developer options:** turn on USB debugging, to install from the computer.

### 2. On the computer

This repository holds only the app module, called `app`. The Gradle project around it comes from the [`build-setup/`](build-setup/) folder:

```
git clone <this repository> auto-clicker/app
cp -r auto-clicker/app/build-setup/. auto-clicker/
cd auto-clicker
```

Then either:

- open the `auto-clicker` folder in Android Studio and press **Run**, or
- build from the command line with the Android SDK installed. Point `ANDROID_HOME` to the SDK, or create `local.properties` with `sdk.dir=<path to the SDK>`, then run:
  ```
  ./gradlew :app:installDebug
  ```
  On Windows, run `gradlew.bat :app:installDebug` instead.

### 3. In the app

1. Open **auto-clicker**. Allow the Shizuku permission when asked.
2. Allow **Display over other apps** when asked.
3. Allow the camera and the microphone, only if you use photo or video steps. The app asks when you add one.

### First run

1. **Touch Recorder → Start recording** (on the first screen, the menu), make a few taps in any app, then tap the red **REC** bubble.
2. **Scripts → + New script**, then **+ Touches** to pick them.
3. Press **Run script**. After a short countdown the touches play back. Tap the floating bubble to stop.

The full walk-through is under **Tutorial** in the app menu, and in [docs/PROJECT.md](docs/PROJECT.md#tutorial-your-first-script).

## More

- **[docs/PROJECT.md](docs/PROJECT.md):**
  - a summary and a tutorial;
  - how the project was built, phase by phase;
  - how to use every feature;
  - how it works inside;
  - limits, such as how long a color must stay on screen;
  - the design decisions;
  - the test checklist;
  - the plans: a better design and a ready-to-install APK.
- **In the app:** **Tutorial** walks through a first script, and **Help** lists every step a script can use: what it does, how it works, its text form and an example.
