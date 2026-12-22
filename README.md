# PocketSyntax

A code editor and project builder for Android, written in Java. It edits Gradle-layout Android projects and builds them either on the phone or with GitHub Actions.

This is the full version. A lite beta without the on-device compiler exists for Sketchware.

## Build with Android Studio

Requirements: Android Studio Ladybug or newer, JDK 17 (the bundled one works).

1. Clone the repo and open the root folder in Android Studio.
2. Let Gradle sync. The wrapper downloads Gradle 8.13, and the Android Gradle Plugin is 8.12.0.
3. Run the `app` configuration, or from a terminal:

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

## What is inside

- `app/src/main/java/com/vcode/mini`: the app. `Pc*` classes are the on-device build engine, `GitHubBuild` is the GitHub Actions build.
- `app/libs`: the tools the on-device build uses: ECJ (compiler), R8/D8 (dexer) and a modified ApkSigner that also supports pre-Oreo devices.
- `app/src/main/jniLibs`: `libaapt2.so` for `arm64-v8a` and `x86_64`. The app runs it from the native library folder, so the module sets `useLegacyPackaging true`.
- `app/src/main/assets/toolchain`: `android.jar`, AndroidX class jars and dex files, and the signing key, which the on-device build packs into the APK.

## Notes

- The on-device build compiles Java only (no Kotlin).
- Applications crash into `DebugActivity`, which shows the stack trace so it can be copied.
