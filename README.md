# Idea Inbox

**Record a thought from your wrist. Decide what to do with it later.**

Idea Inbox is a voice notebook for Wear OS and Android. It works when the phone is out of reach: the watch saves the recording first, then sends it through the paired phone when connectivity returns. A private server transcribes the audio and turns each distinct thought into a card you can review.

[First recording](#first-recording) · [Build and install](#build-and-install) · [Connect the server](#connect-the-server) · [Privacy](#privacy) · [Operator guide](server/README.md)

> **Pilot status** — Local recording works without an account or server. The phone emulator and the server pipeline have been tested separately. End-to-end delivery on a physical watch and phone still needs verification.

## One recording, two decisions

> “Research offline voice recorders for my watch. Also, make it easier to share.”

| What the inbox keeps | What happens next |
| :--- | :--- |
| **Research** · Offline watch recorders | Propose a comparison of recording limits, offline use, phone sync and privacy. |
| **Needs clarification** · Easier sharing | Ask: *What do you want to share, and with whom?* |

This example illustrates the distinction between asking for research and thinking out loud. Hermes drafts a plan for explicit research requests and assesses other ideas without executing them. It does **not** browse for sources, schedule work or write notes into long-term memory. Each interpretation keeps a quote from the transcript so you can check it against what the model heard.

## First recording

1. Open **Idea Inbox** on either device. Grant microphone access the first time. On a watch, assign the app to a Home-button shortcut if your firmware supports it.
2. Wait for the vibration and **Recording** before speaking. No button needs to stay pressed. If the OS resumes the app instead of starting a recording, tap **Record**.
3. Tap **Stop & save**. The second vibration confirms a local save. Recordings stop at five minutes. **Discard** asks for confirmation.

| Screen | Meaning |
| :--- | :--- |
| **Saved here** | The device has a local recording. You can put your wrist down. |
| **Local only** | Sync is off. The recording stays on this device. |
| **Awaiting receipt** | The watch has started the transfer and is keeping its copy. |
| **Server received** | The server acknowledged storage. Transcription and interpretation are separate steps. |

> [!IMPORTANT]
> Do not clear app storage or uninstall with queued recordings. An interrupted `.part` file is not uploaded and may not be recoverable.

## How a note travels

```mermaid
flowchart LR
    W[Wear OS] -->|Opt-in relay| P[Android phone]
    P -->|HTTPS upload| D[(Private inbox)]
    D --> T[Local Whisper]
    T --> H[Hermes interpretation]
    H --> R[Review cards]
    R -. Explicitly shared .-> B[Paperband briefing]
```

The watch needs the phone **eventually**, not while you speak. The phone can also record directly. Every capture has a UUID: resending the same audio returns the original receipt instead of creating a duplicate. A different recording cannot overwrite that ID.

## Build and install

Use **JDK 17**, **Android SDK 36**, and the included Gradle wrapper. Both apps target Android API 30 or later. Run the commands below in PowerShell at the repository root.

| Target | Build a signed release¹ | Install with only that device connected |
| :--- | :--- | :--- |
| Phone | `.\gradlew.bat assemblePhoneRelease` | `.\gradlew.bat installPhoneRelease` |
| Watch | `.\gradlew.bat assembleWearRelease` | `.\gradlew.bat installWearRelease` |

¹ Release signing requires the local key described below. On another machine, use `.\gradlew.bat assembleDebug` to build both test APKs with the same debug key.

**Both devices connected?** Build once and target each serial explicitly. Replace `PHONE_SERIAL` and `WATCH_SERIAL` with the corresponding values from `adb devices -l`.

```powershell
.\gradlew.bat assemblePhoneRelease assembleWearRelease
adb devices -l
adb -s PHONE_SERIAL install -r app/build/outputs/apk/phone/release/app-phone-release.apk
adb -s WATCH_SERIAL install -r app/build/outputs/apk/wear/release/app-wear-release.apk
```

<details>
<summary><strong>Signing and upgrades on Windows</strong></summary>

The two flavors share the package ID `app.ideainbox.capture`. Wear Data Layer requires matching signing certificates. Install one flavor per device and never mix debug and release across the pair.

Gradle looks under `%USERPROFILE%\.android\ideainbox\` for `release.p12` (PKCS12, alias `ideainbox`) and `password.dpapi` (raw random bytes protected with Windows CurrentUser DPAPI; the password is their Base64 representation). Keep the configuration cache off when signing. Without those files, release builds are unsigned and the release install tasks are unavailable.

Run `.\gradlew.bat :app:signingReport` to compare the two release certificate fingerprints. A debug install cannot be updated in place with a different signer. Preserve all pending notes before removing it. Keep a secure backup of the keystore and its recoverable password outside Git; copying the DPAPI file alone will not restore access on another machine.

</details>

## Connect the server

**For operators:** follow the [Linux server guide](server/README.md) to provision the upload token, private database and processing worker. The API listens on `127.0.0.1:8787` by default. This is a server-local address, **not** a URL to enter on your phone. Provide a trusted HTTPS endpoint with request limits before pairing.

**On the phone:** open **Setup**, enter the HTTPS base URL without `/v1/ideas` and the dedicated upload token, then tap **Save & sync**. Do not use a Hermes or Paperband administrator credential.

**On the watch:** open **Setup → Enable sync**. This opts in existing queued recordings as well as future recordings. Only the phone needs the upload credential.

**To review:** use the [operator commands](server/README.md#private-operator-workflow) to list cards, answer a question by full ID, archive a card or share it with the optional briefing reader. A correction returns the card to private review. Review is currently a server-side workflow, not an Android inbox screen.

## Privacy

| Boundary | Data involved |
| :--- | :--- |
| Watch → phone | Opt-in Wear Data Layer transfers may use Google cloud sync. |
| Phone → server | The phone uses Android Keystore to protect its upload configuration. Audio travels over HTTPS and is retained in SQLite. |
| Server → model | Speech recognition runs locally. The configured remote model receives transcript text, selected context, recent titles and relevant corrections. |
| Inbox → Paperband | Only explicitly shared, open cards are eligible. The preview contains a short ID, title, type and clarification question, not audio or full transcripts. |

There is no automatic expiration policy. Choose a retention and backup policy before recording sensitive material. Archiving a card does not erase its source audio.

## Verify a setup

```powershell
.\gradlew.bat lintPhoneRelease lintWearRelease
```

```bash
# Linux, from the repository root
python3 -m unittest discover -s server
```

The [live smoke test](server/idea_smoke.py) uses synthetic speech, a disposable database and the configured model. It checks upload, retry, transcription, interpretation and the opt-in briefing preview without publishing a report.

For a physical test, disconnect the watch, record a short non-sensitive note, then reconnect with the phone locked. Check that both queues drain and the server has **one capture and one transcript**. If the transfer stalls, check the app signatures, pairing, Google Play services and phone upload settings before retrying.

---

[Shared Android code](app/src/main/) · [Phone](app/src/phone/) · [Wear OS](app/src/wear/) · [Server](server/) · [Operator guide](server/README.md)

The watch also includes a separate **Reels** shortcut. It opens [Instagram Reels](https://www.instagram.com/reels/) in a browser and does not handle credentials or send messages. DM sharing depends on Instagram’s watch-browser interface.
