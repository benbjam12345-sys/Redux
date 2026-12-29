# FanForge Quest — three-step fan-game manager

Quest-oriented Android app source for managing explicitly selected fan-game APKs and per-game mod files.

## Features
- Lists launchable installed apps so you can mark only the fan games you want to manage.
- Imports APK files and lets you select an imported APK as the target, or select a previously installed fan game.
- Imports `.dll` and `.so` files into a separate profile for the selected target.
- Three-step workflow: **Patch / Validate Inputs → Remove Restrictions / Compatibility Notice → Install Modified APK**.
- Installs an imported original APK through Android's standard installer. The modified-APK install button only becomes enabled when a genuine prepared APK exists.

## Current limitation
This build performs input validation; it does not create a modified APK, remove app protections, or inject arbitrary DLLs into another process. No game-specific patch adapter is included because no exact target fan-game APK and compatible mod-loader integration have been supplied. Generic restriction removal is not implemented. A Windows `.dll` does not automatically run on Quest/Android; mod formats must match the game's engine, version, ABI and loader.

## Build
Open this project in Android Studio with JDK 17, Android SDK platform 35, and Gradle 8.9 or compatible. Run `assembleDebug`. The APK will be at `app/build/outputs/apk/debug/app-debug.apk`.

A GitHub Actions workflow builds a debug APK for testing. It is signed with the standard debug key, not a Play Store release key.


## Core Tag / Seralyth troubleshooting (v0.7.0)
- If the target package is `com.CoreLLCs.CoreTag` and the uploaded file name contains `Seralyth`, Step 2 now offers a direct switch to an installed official Gorilla Tag package when found.
- If official Gorilla Tag is not installed, you can stage the uploaded files and import an APK; staged files are copied only if the APK package ID is `com.AnotherAxiom.GorillaTag`.
- This transfer only organizes files in FanForge's private profile. It does not install BepInEx, write into another app's sandbox, bypass protections, or guarantee mod execution. The game needs a loader and a plugin compatible with its build.
