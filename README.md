# Idea Inbox — private Android pilot

Build with JDK 17, Android SDK 36 and `gradlew.bat assembleDebug lintPhoneDebug lintWearDebug`. Both variants must be built with the same signer. Install `app/build/outputs/apk/phone/debug/app-phone-debug.apk` on phone and `app/build/outputs/apk/wear/debug/app-wear-debug.apk` on watch. Debug APKs are for personal testing, not distribution.

Launch Idea Inbox, grant microphone access, wait for vibration and Recording, then speak. Tap Stop & save. Limit five minutes. Discard requires confirmation. Foreground recording uses the mic while the screen sleeps. Configure Home double press to launch Idea Inbox if available. Verify cold and warm launches; the OS may just resume an existing activity. A tap on Record is the fallback. The Reels launcher opens Instagram Web, not a native client. Sign in only on instagram.com; test one DM manually with a chosen friend. No DM automation.

Local only until setup. Do not uninstall or clear storage with queued notes. Interrupted `.part` files are not uploaded and may not be recoverable. To enable private delivery, provision a separate HTTPS upload endpoint and enter its base URL and scoped token in phone Setup. This queues all saved notes for upload. Never use a Hermes or Paperband admin key. On watch, Setup → Enable sync opts saved and future notes into Google Wear Data Layer (can use cloud). Phone relay requires a paired phone online eventually, not during recording. Server receipt is not transcription success. Server retention and remote model processing must be agreed before using personal recordings. Do not use with sensitive material during pilot.

Validate by disabling connectivity, recording on watch, reconnecting, then checking one UUID in server DB, one transcript, and queue drain on both devices. Repeat with phone locked, a nonmatching receipt, expired token, interruption and reboot. Watch retains file until ack. If transfer stalls check both app versions and Google Play services. Never delete unsent notes to fix a stall.

## Signed releases (Windows)

Both flavors use one certificate. The signing PC uses `%USERPROFILE%\.android\ideainbox\release.p12` (PKCS12, alias `ideainbox`) and `password.dpapi` (Windows CurrentUser DPAPI protecting raw random bytes; their Base64 representation is the password). Neither file belongs in Git. Without this pair, release builds are unsigned and release install tasks are unavailable. Keep the configuration cache off for signing. Back up the keystore and its recoverable password in secure storage before replacing the Windows profile; the DPAPI file alone is not portable.

```powershell
.\gradlew.bat assemblePhoneRelease assembleWearRelease
adb devices
adb -s <phone-serial> install -r app/build/outputs/apk/phone/release/app-phone-release.apk
adb -s <watch-serial> install -r app/build/outputs/apk/wear/release/app-wear-release.apk
```

Replace the serial placeholders. With only the intended target connected, ` .\gradlew.bat installPhoneRelease` or ` .\gradlew.bat installWearRelease` builds and installs in one step. Never install both variants onto the same device. A debug install has a different signer; preserve pending recordings before removing it. Future release updates must retain the same key.

## Server

[Server code, tests and setup](server/README.md) live in `server/`. The Android project remains at the repository root. Paperband is an optional briefing consumer, not a server dependency.
