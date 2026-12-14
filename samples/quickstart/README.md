# Galvanizer quick start sample: a notes app with one action

The notes app from `docs/QUICKSTART_FIRST_ACTION.md`, as a project that builds on its own. One screen, one action
(`add_note`: a title and an optional date). Confirm shows a Toast with the values; nothing is saved. The code in the
quick start is copied from this folder; `tools/check-quickstart.ps1` fails if the two differ.

Android 8.0 (API 26) or higher, 64-bit devices only. No model file is included.

## 1. Add the library

Galvanizer is not on a public repository yet. Build it once from the root of the repository; it goes to the local
Maven repository, which the app reads with `mavenLocal()`:

```
.\gradlew publishToMavenLocal "-Pabis=arm64-v8a,x86_64"
```

The version in `app/build.gradle.kts` must be the one built (`galvanizer.version` in `gradle.properties`).

## 2. Push the model file

From the root of the repository, with your device or emulator connected:

```
.\tools\push-model.ps1 -AppId com.example.notes -ModelPath <path to base100v2.gguf>   # Windows
tools/push-model.sh com.example.notes <path to base100v2.gguf>                       # macOS, Linux
```

Short form: `.\tools\push-model.ps1 notes` finds the app from a part of its id, and takes the model file from the
environment variable `GALVANIZER_MODEL` (set it once with `setx GALVANIZER_MODEL <path to base100v2.gguf>`). With a
phone and an emulator connected, it uses the emulator.

Demo APK with the model inside: build with `-PbundleModel=<path to base100v2.gguf>`. The debug APK then carries the model, and
the app copies it to `files/models` on its first start, so no push is needed. The release APK is built this way.

The app must be installed first (step 3 installs it), so on a new device run step 3, then this step, then start the
app again. Without the script:

```
adb shell mkdir -p /sdcard/Android/data/com.example.notes/files/models
adb push <path to base100v2.gguf> /sdcard/Android/data/com.example.notes/files/models/base100v2.gguf
```

## 3. Run

From this folder:

```
.\gradlew.bat :app:installDebug      # Windows
./gradlew :app:installDebug          # macOS, Linux
```

Then open Notes on the device. The Android SDK is found through `ANDROID_HOME` or `sdk.dir` in `local.properties`.

## 4. Say something to the bar

Tap the bar, then say or type:
- "add a note buy milk": the card shows "Add a note: title buy milk". Confirm shows the Toast
  `addNote(title=buy milk, day=null)`.
- "add a note call the bank tomorrow": the card shows "Add a note: title call the bank, day" and the date of
  tomorrow. Confirm shows the same values in the Toast.

The first tap loads the model ("Getting ready…"). If the model file is missing, a debuggable app logs the adb commands
with the tag `Galvanizer`.
