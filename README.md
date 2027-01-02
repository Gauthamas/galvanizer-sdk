# Galvanizer SDK 0.9.2

Galvanizer is an on-device command bar for Android apps. The user types or says a command ("add a note buy milk"), a
small language model on the phone maps it to one of the actions the app declares, and the app runs it after a
preview. Nothing is sent to a server: the model runs on the device, and the libraries need no INTERNET permission.

[![Demo](https://img.youtube.com/vi/vj7BYINDrPg/maxresdefault.jpg)](https://www.youtube.com/watch?v=vj7BYINDrPg)

*Demo*

## Add Galvanizer to your app

The bar is made of plain Android Views, and `GalvanizerBar.attach` takes an `Activity`. It works in apps built with
Views (XML layouts) and in apps built with Jetpack Compose. A Views-only app does not need Compose.

Before you start: Galvanizer is not on a public Maven repository, so an app cannot resolve
`in.gauthama.galvanizer:galvanizer-android:0.9.2` until you build this repository once into your local Maven repository.
That build needs a llama.cpp checkout at a pinned commit, the NDK and CMake. See [Requirements](#requirements) and
[Build the libraries](#build-the-libraries) below, and [Troubleshooting](docs/TROUBLESHOOTING.md) if the build or the
dependency fails.

The documents then hold the full integration steps. They are in `docs` and in the release of this version.

- [Quick start](docs/QUICKSTART_FIRST_ACTION.pdf): add the bar and the first action to an app. Start here.
- [Integration brief](docs/INTEGRATION_BRIEF.pdf): a short brief for a coding agent that integrates Galvanizer into an app.
- [API reference](docs/API_DOC_DRAFT.pdf): the API and integration reference (draft).

## What is in this repository

| Folder | What it is |
|---|---|
| `galvanizer-core` | Action declarations, the registry, the checks, the mapper interface. Plain Kotlin. |
| `galvanizer-bar` | The command bar view: input, mic, card, buttons. |
| `galvanizer-mapper-slm` | The mapper on llama.cpp: one GGUF model file, native code for arm64-v8a and x86_64. |
| `galvanizer-android` | `GalvanizerBar.attach`: the bar driven by core and the mapper, voice, hints. The one an app adds. |
| `galvanizer-sample` | Plants: a feature tour of the API (several screens, guided forms, undo). |
| `samples/quickstart` | Notes: the smallest app, one action. Its code is the code of the quick start. |
| `galvanizer-bar-demo` | Test hosts for the bar alone (Compose, Views, themes). |
| `tools` | `push-model` (puts the model on a device), `release.ps1`, `check-quickstart.ps1`. |
| `docs/design` | The first system design and the bar screens. |

## Requirements

- Android 8.0 (API 26) or higher, 64-bit devices (arm64-v8a, or x86_64 on the emulator).
- To build: a JDK, the Android SDK with the NDK and CMake 3.31.6, and a llama.cpp checkout at
  `..\GalvanizerDeps\llama.cpp` (or `-PllamaDir=<path>`) at the commit pinned in `galvanizer-mapper-slm\build.gradle.kts`.
- The model file `base100v2.gguf` (91,726,976 bytes). It is not in the repository: it is in the release.

## Build the libraries

Galvanizer is not on a public Maven repository yet. Build it once; it goes to the local Maven repository:

```
.\gradlew publishToMavenLocal "-Pabis=arm64-v8a,x86_64"
```

An app then reads it with `mavenLocal()` and adds one dependency:

```kotlin
implementation("in.gauthama.galvanizer:galvanizer-android:0.9.2")
```

Without `-Pabis` only arm64-v8a is built, and the app does not run on the x86_64 emulator.

## Put the model on the device

The app passes the model path to `SlmConfig(modelPath)`; the samples use `getExternalFilesDir("models")`. Install the
app, then push the model:

```
.\tools\push-model.ps1 <part of app id> <path to base100v2.gguf>     # Windows
tools/push-model.sh <part of app id> <path to base100v2.gguf>        # macOS, Linux
```

Demo APKs can carry the model instead: build the samples with `-PbundleModel=<path to base100v2.gguf>`. The debug APK
then holds the model, and the app copies it to `files/models` on its first start. The APKs in the release are built
this way.

## Try it

1. Install a sample APK from the release (`adb install galvanizer-plants-sample-0.9.2-debug.apk`), or build one:
   `.\gradlew :galvanizer-sample:installDebug`.
2. Open the app, tap the round button, then type or say a command, for example "water fern" or
   "plan care for the fern".
3. The first tap loads the model ("Getting ready…"). A card shows what will run; Confirm runs it.

Voice: the app declares `RECORD_AUDIO`, and the bar asks for it on the first tap of the mic. Speech is recognized on the
device (Android 12+), else by the speech service of the phone. While you speak, the words show in the input field, on
up to two lines.

## Release 0.9.2

The release holds the Notes and Plants sample APKs and Alkaa 3.4.2 with the bar added (debug builds, the model inside),
the model file, the three documents, the licences and `SHA256SUMS.txt`.

## Licences

- Galvanizer SDK (the code in this repository): Apache License 2.0, `LICENSE`.
- The model (`base100v2.gguf`, fine-tuned from HuggingFaceTB/SmolLM2-135M-Instruct): Apache License 2.0,
  `LICENSE-MODEL.txt` in the release.
- Alkaa (https://github.com/igorescodro/alkaa): Apache License 2.0, `LICENSE-ALKAA.txt` in the release. The Alkaa APK is a
  modified build with the command bar added.
- llama.cpp: MIT, from its own repository (not in this one).
