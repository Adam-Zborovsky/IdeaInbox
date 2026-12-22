# Idea Inbox — private Android pilot

Build with JDK 17, Android SDK 36 and `gradlew.bat assembleDebug lintPhoneDebug lintWearDebug`. Both variants must be built with the same signer. Install `app/build/outputs/apk/phone/debug/app-phone-debug.apk` on phone and `app/build/outputs/apk/wear/debug/app-wear-debug.apk` on watch. Debug APKs are for personal testing, not distribution.

Launch Idea Inbox, grant microphone access, wait for vibration and Recording, then speak. Tap Stop & save. Limit five minutes. Discard requires confirmation. Foreground recording uses the mic while the screen sleeps. Configure Home double press to launch Idea Inbox if available. Verify cold and warm launches; the OS may just resume an existing activity. A tap on Record is the fallback. The Reels launcher opens Instagram Web, not a native client. Sign in only on instagram.com; test one DM manually with a chosen friend. No DM automation.

Local only until setup. Do not uninstall or clear storage with queued notes. Interrupted `.part` files are not uploaded and may not be recoverable. To enable private delivery, provision a separate HTTPS upload endpoint and enter its base URL and scoped token in phone Setup. This queues all saved notes for upload. Never use a Hermes or Paperband admin key. On watch, Setup → Enable sync opts saved and future notes into Google Wear Data Layer (can use cloud). Phone relay requires a paired phone online eventually, not during recording. Server receipt is not transcription success. Server retention and remote model processing must be agreed before using personal recordings. Do not use with sensitive material during pilot.

Validate by disabling connectivity, recording on watch, reconnecting, then checking one UUID in server DB, one transcript, and queue drain on both devices. Repeat with phone locked, a nonmatching receipt, expired token, interruption and reboot. Watch retains file until ack. If transfer stalls check both app versions and Google Play services. Never delete unsent notes to fix a stall.

## Server

[Server code, tests and setup](server/README.md) live in `server/`. The Android project remains at the repository root. Paperband is an optional briefing consumer, not a server dependency.
