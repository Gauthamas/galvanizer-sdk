# Troubleshooting setup

Common problems when building Galvanizer and adding it to an app, with their cause and fix. The versions below are the
ones in the build files of this repository.

## Versions this repository builds with

| What | Version | Where it is set |
|---|---|---|
| Gradle (wrapper) | 8.13 | `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle plugin | 8.13.2 | `build.gradle.kts` |
| Kotlin | 2.2.21 | `build.gradle.kts` |
| compileSdk / minSdk | 36 / 26 | the `build.gradle.kts` of each module |
| Java and Kotlin target | 11 | the `build.gradle.kts` of each module |
| NDK | 29.0.13113456 | `galvanizer-mapper-slm/build.gradle.kts` |
| CMake | 3.31.6 | `galvanizer-mapper-slm/build.gradle.kts` |
| llama.cpp commit | `ed2153e708de813c35559102aed43b3085179c27` | `galvanizer-mapper-slm/build.gradle.kts` (`llamaCommit`) |
| Galvanizer version | 0.9.2 | `gradle.properties` (`galvanizer.version`) |

The repository does not pin a JDK version. It sets no Gradle toolchain and no JDK path. Use a JDK that the Android
Gradle plugin version above supports.

## The app cannot find the Galvanizer dependency

Symptom: the app build fails with

```
Could not find in.gauthama.galvanizer:galvanizer-android:0.9.2.
```

Cause: Galvanizer is not on Google Maven or Maven Central. It has to be built into your local Maven repository first.

Fix:

- In this repository, run `.\gradlew publishToMavenLocal "-Pabis=arm64-v8a,x86_64"`.
- In the app, add `mavenLocal()` to the dependency repositories in `settings.gradle.kts`, as `samples/quickstart` does.

The same error appears on a CI machine, which has no local Maven repository of yours. Build Galvanizer there first, or
run the app build on your own machine.

## The build stops at the llama.cpp check

Symptom: building or publishing fails with

```
llama.cpp at <path> is at '<commit>', expected pinned ed2153e708de813c35559102aed43b3085179c27
```

Cause: llama.cpp is not in this repository. `galvanizer-mapper-slm` builds it from a checkout next to this repository,
`..\GalvanizerDeps\llama.cpp`, and checks that the checkout is at the pinned commit. The message shows an empty commit
when the folder is missing or is not a git checkout.

Fix:

- Clone llama.cpp to `..\GalvanizerDeps\llama.cpp` and check out the pinned commit:
  `git -C ..\GalvanizerDeps\llama.cpp checkout ed2153e708de813c35559102aed43b3085179c27`.
- Or keep the checkout somewhere else and pass its path: `-PllamaDir=<path>`.

The check runs for tasks whose name contains `assemble`, `install`, `publish`, `Native` or `AndroidTest`. Other tasks,
such as unit tests, do not run it.

## The app does not run on the emulator

Cause: without `-Pabis`, only `arm64-v8a` native code is built, so the app does not run on an `x86_64` emulator.

Fix: publish with `"-Pabis=arm64-v8a,x86_64"`, as above, then rebuild the app.

## The NDK or CMake is missing

Symptom: the native build of `galvanizer-mapper-slm` fails because the NDK or CMake version is not installed.

Fix: install NDK `29.0.13113456` and CMake `3.31.6` with the Android SDK Manager. These are the versions the build files
name.

## A call compiles in the samples but not in your app

Symptom: the Galvanizer dependency resolves, but a call from the documents or the samples is an unresolved reference.

Cause: the version number stays 0.9.2 while the code changes. Your local Maven repository may hold an older build of
0.9.2.

Fix: update this repository and run `publishToMavenLocal` again, then rebuild the app.

## The model fails to load

Symptom: the mapper state is Failed with "Unknown prompt format".

Cause: the model file carries a prompt format tag that this version does not know. See "Model files and prompt formats"
in `galvanizer-android/README.md`.

Fix: use the model file from the release of this version, `base100v2.gguf` (91,726,976 bytes), and check its size after
pushing it. A per-app adapter must be trained on the same base model.
