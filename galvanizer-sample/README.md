# Plants: a feature tour of Galvanizer

A small app with three screens (Plants, Settings, Care) and seven actions that show the declaration language and the
command bar. The data is in memory only: nothing is saved, and there is no database and no server.

- `src/main/kotlin/in/gauthama/galvanizer/sample/Actions.kt`: every action, each with a one-line comment naming the feature.
- `src/main/kotlin/in/gauthama/galvanizer/sample/Data.kt`: the in-memory data.
- `src/main/kotlin/in/gauthama/galvanizer/sample/PlantsActivity.kt`: the screens, which only show the data, and the bar.
- `src/test/kotlin/in/gauthama/galvanizer/sample/ActionsTest.kt`: the setup check as a JVM test.

## Features and where they are used

Lines are in `Actions.kt` unless another file is named. Sections are in `docs/API_DOC_DRAFT.md`.

| Feature | Where | Section |
|---|---|---|
| `text` value | line 21 (`add_plant`), line 67 (`plan_care`) | Parameters (`ActionBuilder`) |
| `number` value | line 40 (`log_height`) | Parameters (`ActionBuilder`) |
| `date` value | line 28 (`water_plant`), line 62 (`plan_care`) | Parameters (`ActionBuilder`) |
| `time` value | line 63 (`plan_care`) | Parameters (`ActionBuilder`) |
| `dateTime` value | line 78 (`add_reminder`) | Parameters (`ActionBuilder`) |
| `duration` value | line 64 (`plan_care`) | Parameters (`ActionBuilder`) |
| Optional values | lines 64, 67 (`optional(none = ...)`), line 78 (`optional()`) | Optional values and defaults |
| Default values | line 28 (`default("today")`), lines 65 to 66 and 79 to 81 (`default("never")`) | Optional values and defaults |
| A choice | line 50 (`set_units`) | Choices: `choice`, `labels`, `aliases` |
| A choice with labels and aliases | lines 79 to 81 (`add_reminder`) | Choices: `choice`, `labels`, `aliases` |
| Item values matched against a list | line 17 (`items`), lines 28, 34, 40, 57, 77 (`item`) | `RegistryBuilder.items` (list); Items: `item` |
| `requires` | line 82 (`add_reminder`) | `requires` |
| `destructive()` | line 34 (`delete_plant`) | `destructive` and `confirm` |
| `confirm()` | line 83 (`add_reminder`) | `destructive` and `confirm` |
| An inverse for Undo | line 24 (`add_plant`) | Undo and what it receives |
| `fail()` with a message | line 44 (`log_height`) | Failure helpers |
| `guided()` with 4 required values and optional fields with a default or a "none" label | lines 54 to 74 (`plan_care`) | Guided mode; `guided` |
| Several screens | line 15 (`screens`), `availableOn` in each action | `RegistryBuilder.screens`; `availableOn` |
| The `screen` parameter | `PlantsActivity.kt` line 57 | Screens; `GalvanizerBar.attach` |
| `onScreenChanged()` | `PlantsActivity.kt` line 63 | Screens |
| `Galvanizer.avoid` for a bottom corner view | `PlantsActivity.kt` line 53 | `Bar.Options` and `Bar.avoid` |
| `Galvanizer.checkAll` | `ActionsTest.kt` line 11 | Checking and testing without a device; `Galvanizer.check` / `checkAll` |

The sample attaches the bar with `confirmEveryCall = true` (`PlantsActivity.kt` line 57), so every call shows a preview
with Confirm and Cancel, not only the `destructive()` and `confirm()` actions.

## Run it

**1. The library.** The sample is a module of this repository and builds the library from its source here
(`project(":galvanizer-android")`), so there is no library folder to set up.

**2. Build and install.** From the root of the repository, with one device or emulator connected:

```
.\gradlew.bat :galvanizer-sample:installDebug                  # a 64-bit phone (arm64-v8a)
.\gradlew.bat :galvanizer-sample:installDebug -Pabis=x86_64    # an emulator
```

On macOS and Linux use `./gradlew`. The app needs Android 8.0 (API 26) or higher on a 64-bit device.

**3. Push the model file.** The model file (`base100v2.gguf`) is not in the repository or the APK. The app must be
installed first. From the root of the repository:

```
.\tools\push-model.ps1 -AppId in.gauthama.galvanizer.sample -ModelPath <path to base100v2.gguf>   # Windows
tools/push-model.sh in.gauthama.galvanizer.sample <path to base100v2.gguf>                       # macOS, Linux
```

Short form: `.\tools\push-model.ps1 galvanizer.sample` finds the app from a part of its id, and takes the model file from
the environment variable `GALVANIZER_MODEL` (set it once with `setx GALVANIZER_MODEL <path to base100v2.gguf>`) or from
`build\release`. With a phone and an emulator connected, it uses the emulator.

Demo APK with the model inside: build with `-PbundleModel=<path to base100v2.gguf>`. The debug APK then carries the model, and
the app copies it to `files/models` on its first start, so no push is needed. The release APKs are built this way.

Without the script:

```
adb shell mkdir -p /sdcard/Android/data/in.gauthama.galvanizer.sample/files/models
adb push <path to base100v2.gguf> /sdcard/Android/data/in.gauthama.galvanizer.sample/files/models/base100v2.gguf
```

**4. Try it.** Open "Plants (Galvanizer sample)", tap the bar and say or type a sentence. The first tap loads the model
("Getting ready…"). The model proposes a call and the bar checks it, so the result can differ from what is listed here;
see "Honest limits" in the API doc.

| Screen | Sentence | What it shows |
|---|---|---|
| Plants | "add a rose" | A preview, then Done with Undo. |
| Plants | "water the basil today" | A preview; the date is filled in. |
| Plants | "delete the fern" | A preview with Confirm and Cancel. |
| Plants | "the fern is 30 cm tall" | A preview with the number. |
| Plants | "the fern is 0 cm tall" | After Confirm: "Couldn't do that: a height must be more than 0 cm". |
| Settings | "use imperial units" | A preview with the choice. |
| Care | "plan care for the fern" | The guided form: the missing values one at a time, then a summary. |
| Care | "remind me about the basil once a week" | The repeat needs a date and time, so the bar asks for it. |
| Plants | "remind me about the fern" | `add_reminder` is available only on Care, so it does not run here. |

The bar also shows sample sentences: the rotating hint in the empty input and the help list come from `examples(...)`.

## Tests

- `ActionsTest` (JVM, no device): `.\gradlew.bat :galvanizer-sample:testDebugUnitTest`. It fails if `checkAll` finds
  anything in the actions.
- `src/androidTest`: tests of the bar on a device or emulator. Some of them reached into the activity and need
  updating; see the comment in `TestMappers.kt`.
