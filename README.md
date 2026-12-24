# <img src="docs/icon.svg" width="36" height="36" align="top" alt="Idea Inbox icon" /> Idea Inbox

**Record a thought from your wrist. Decide what to do with it later.**

Idea Inbox is a voice notebook for Wear OS and Android. It works when the phone is out of reach: the watch saves the recording first, then sends it through the paired phone when connectivity returns. A private server transcribes the audio locally and turns each distinct thought into a structured card you can review, answer, or archive directly from your phone.

[Screenshots](#screenshots) · [First recording & widgets](#first-recording--widgets) · [How a note travels](#how-a-note-travels) · [Build and install](#build-and-install) · [Connect the server](#connect-the-server) · [Privacy](#privacy) · [Operator guide](server/README.md)

> **Pilot status** — Local recording works without an account or server. On mobile, you can browse previous recordings, replay audio offline, read transcripts, triage Hermes idea cards, and control sync and retention settings.

## Screenshots

### Mobile (Android)

| Recordings & Search | Audio Player & Transcript | Hermes Idea Cards | Settings & Timer Control |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/mobile-recordings.png" width="190" alt="Mobile recordings history" /> | <img src="docs/screenshots/mobile-detail.png" width="190" alt="Mobile recording transcript and player" /> | <img src="docs/screenshots/mobile-cards.png" width="190" alt="Hermes idea cards triage" /> | <img src="docs/screenshots/mobile-settings.png" width="190" alt="Mobile settings screen" /> |

### Watch (Galaxy Watch 8 Classic · Wear OS)

| Wrist Capture |
| :---: |
| <img src="docs/screenshots/watch-capture.png" width="210" alt="Galaxy Watch 8 Classic recording screen" /> |

## One recording, two decisions

> “Research offline voice recorders for my watch. Also, make it easier to share.”

| What the inbox keeps | What happens next |
| :--- | :--- |
| **Research** · Offline watch recorders | Propose a comparison of recording limits, offline use, phone sync and privacy. |
| **Needs clarification** · Easier sharing | Ask: *What do you want to share, and with whom?* |

This example illustrates the distinction between asking for research and thinking out loud. Hermes drafts a plan for explicit research requests and assesses other ideas without executing them. It does **not** browse for sources, schedule work or write notes into long-term memory. Each interpretation keeps a quote from the transcript so you can check it against what the model heard.

## First recording & widgets

### On your watch (Galaxy Watch 8 Classic / Wear OS)
1. **Add a Watch Tile:** swipe left from your watch face → **Add tile** → choose either **Idea Inbox** (full-size concentric capture pod + sync status) or **Idea Inbox · Compact** (small pill capture tile).
2. **Optional Watch Face Complication or Button Shortcut:**
   - Long-press your watch face → **Customize** → assign any complication slot (`SHORT_TEXT`, `LONG_TEXT`, `SMALL_IMAGE`, or `MONOCHROMATIC_IMAGE`) to **Idea Inbox Record** for one-tap capture straight from the watch face.
   - Or assign **Idea Inbox** to **Home button → Double press** (or set Idea Inbox as the watch digital assistant for **Home button → Press and hold**).
3. Two optional **cancel timers** (`Off`, `3s`, or `5s` for each in **Settings**) guard against accidents. A red countdown before recording lets you cancel or open **Settings** before the microphone opens. A matching red countdown after **Stop and save** lets you **Discard**, **Keep recording**, or **Save now** before the note is finalized. Wait for the short vibration (`45 ms`) and **RECORDING** timer before speaking; the second vibration (`100 ms`) confirms a durable local save.

### On your phone
1. Opening **Idea Inbox** opens your **Recordings** inbox without turning on the microphone (auto-record on launch can be enabled in **Settings** if preferred, protected by the same cancel timer).
2. Tap any recording to play back the audio (from local phone cache or downloaded over HTTPS from your server), copy/share the full transcript, retry failed transcriptions, or answer clarification questions on Hermes **Idea Cards**. Accidental recordings with no intended thought are automatically skipped by Hermes (`Ignored`).

| Status badge | Meaning |
| :--- | :--- |
| **Local only** | Sync is off or unconfigured. The recording stays on this device. |
| **Queued** | Waiting for network or paired phone transfer. |
| **Awaiting receipt** | The watch has started the transfer and is keeping its copy until the server confirms storage. |
| **Server received** | The server stored the M4A capture; waiting for the next Whisper / Hermes worker tick. |
| **Transcribed / N cards** | Local `faster-whisper` and Hermes finished processing and synced back to your phone. |
| **Needs answer** | Hermes has a single clarification question ready for you to answer in the app. |

> [!IMPORTANT]
> Do not clear app storage or uninstall with queued recordings. An interrupted `.part` file is not uploaded and may not be recoverable.

## How a note travels

```mermaid
flowchart LR
    W[Wear OS / Tile Widget] -->|Opt-in relay| P[Android Phone]
    P -->|PUT M4A over HTTPS| D[(Private SQLite Inbox)]
    D --> T[Local faster-whisper]
    T --> H[Hermes Interpretation]
    H --> R[Idea Cards]
    D -->|GET transcripts & cards| P
    P -->|Answer / Archive / Share| R
    R -. Explicitly shared .-> B[Paperband briefing]
```

The watch needs the phone **eventually**, not while you speak. The phone can also record directly. Every capture has a UUID: resending the same audio returns the original receipt instead of creating a duplicate. A different recording cannot overwrite that ID.

## Build and install

Use **JDK 17**, **Android SDK 36**, and the included Gradle wrapper. Both apps target Android API 30 or later. Run the commands below in PowerShell at the repository root.

| Target | Build a signed release¹ | Install with only that device connected |
| :--- | :--- | :--- |
| Phone | `.\gradlew.bat --no-configuration-cache assemblePhoneRelease` | `.\gradlew.bat --no-configuration-cache installPhoneRelease` |
| Watch | `.\gradlew.bat --no-configuration-cache assembleWearRelease` | `.\gradlew.bat --no-configuration-cache installWearRelease` |

¹ Release signing requires the local key described below. On another machine, use `.\gradlew.bat assembleDebug` to build both test APKs with the same debug key.

**Both devices connected?** Build once and target each serial explicitly. Replace `PHONE_SERIAL` and `WATCH_SERIAL` with the corresponding values from `adb devices -l`.

```powershell
.\gradlew.bat --no-configuration-cache assemblePhoneRelease assembleWearRelease
adb devices -l
adb -s PHONE_SERIAL install -r app/build/outputs/apk/phone/release/app-phone-release.apk
adb -s WATCH_SERIAL install -r app/build/outputs/apk/wear/release/app-wear-release.apk
```

<details>
<summary><strong>Signing and upgrades on Windows</strong></summary>

The two flavors share the package ID `app.ideainbox.capture`. Wear Data Layer requires matching signing certificates. Install one flavor per device and never mix debug and release across the pair.

Gradle looks under `%USERPROFILE%\.android\ideainbox\` for `release.p12` (PKCS12, alias `ideainbox`) and `password.dpapi` (raw random bytes protected with Windows CurrentUser DPAPI; the password is their Base64 representation). Keep the configuration cache off (`--no-configuration-cache`) when signing. Without those files, release builds are unsigned and the release install tasks are unavailable.

Run `.\gradlew.bat --no-configuration-cache :app:signingReport` to compare the two release certificate fingerprints. A debug install cannot be updated in place with a different signer. Preserve all pending notes before removing it. Keep a secure backup of the keystore and its recoverable password outside Git; copying the DPAPI file alone will not restore access on another machine.

</details>

## Review recordings in Hermes

With the [private conversation integration](server/README.md#private-hermes-conversation) installed, open **Pinned → Idea Inbox** in the default Hermes profile. Ask about a recording in plain language, or try `/ideas latest`, `/ideas questions` and `/ideas decisions`. A transcript and card snapshot are copied into private chat history; no audio is copied. Sharing a card with Paperband is a separate opt-in.

## Connect the server

**For operators:** follow the [Linux server guide](server/README.md) to provision `IDEA_UPLOAD_TOKEN`, the private SQLite database and the processing worker. The API listens on `127.0.0.1:8787` by default. This is a server-local address, **not** a URL to enter on your phone. Provide a trusted HTTPS reverse proxy with request limits before pairing.

**On the phone:** open **Settings**, enter the HTTPS base URL without `/v1/ideas` and the bearer token, tap **Test connection** to verify latency and server status, then tap **Save & sync**. You can also adjust audio bitrate (`64` or `128 kbps`), max recording duration, haptics, auto-record behavior, and local audio retention (`Keep forever`, `30 days`, or `Server only`).

**On the watch:** open **Setup** and toggle **Phone sync** on. This opts in existing queued recordings as well as future recordings. Only the phone holds the server token in Android Keystore.

**To review:** browse **Recordings** or **Idea Cards** directly in the Android app (or via the [server CLI commands](server/README.md#private-operator-workflow)) to read transcripts, answer clarification questions, archive cards, or toggle Paperband briefing sharing. Answering a clarification returns the card to `revisit` for the next worker tick and resets briefing sharing.

### Where recordings live

| Component | Responsibility |
| --- | --- |
| Idea Inbox · `server/.venv` | Accepts uploads, serves the inbox and transcribes audio locally. |
| `server/data/idea-inbox.sqlite3` | Stores recordings, transcripts, cards and their review history. Back up this database, not just the Git repository. |
| Hermes · separate environment | Interprets transcripts using the default profile. Idea Inbox does not install packages into Hermes or system Python. |
| Paperband · optional | Reads only the shared-card preview. Recording and processing work without it. |

The database, `.env`, private context and virtual environment are ignored by Git. **A fresh clone does not restore your inbox.** See the [operator guide](server/README.md) for verification and migration instructions.

## Privacy

| Boundary | Data involved |
| :--- | :--- |
| Watch → phone | Opt-in Wear Data Layer transfers may use Google cloud sync. Watch keeps its local copy until the phone receives a verified server receipt. |
| Phone → server | The phone uses Android Keystore (AES-GCM) to protect its server URL and token. Audio, transcripts, and card actions travel over authenticated HTTPS and are retained in SQLite. |
| Server → model | Speech recognition (`faster-whisper`) runs locally. The configured remote model receives transcript text, selected context, recent titles and relevant corrections. |
| Inbox → Paperband | Only explicitly shared, open cards are eligible. The preview contains a short ID, title, type and clarification question, never audio or full transcripts. |

There is no automatic server expiration policy. Choose a server retention and backup policy before recording sensitive material. Removing cached audio on your phone or archiving a card does not erase source audio from the server SQLite database.

## Verify a setup

```powershell
.\gradlew.bat --no-configuration-cache lintPhoneRelease lintWearRelease
```

```bash
# Python server unit & integration suite
server/.venv/bin/python -m unittest discover -s server -v
```

The [live smoke test](server/idea_smoke.py) uses synthetic speech, a disposable database and the configured model. It checks upload, retry, transcription, interpretation and the opt-in briefing preview without publishing a report.

For a physical test, disconnect the watch, record a short non-sensitive note from the Watch Tile widget, then reconnect with the phone locked. Check that both queues drain and the mobile app displays the synced capture, audio playback, and transcript.

---

[Shared Android code](app/src/main/) · [Phone](app/src/phone/) · [Wear OS](app/src/wear/) · [Server](server/) · [Operator guide](server/README.md)
