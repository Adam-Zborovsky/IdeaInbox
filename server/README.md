# Idea Inbox — private pilot

## Private Hermes conversation

In the default profile, open **Pinned → Idea Inbox**. Each processed recording becomes a quoted transcript followed by its cards. Discuss one with “Compare the options for the first card.” The sync does not execute requests, browse, or write long-term memory. This creates a second private copy in Hermes history. Archiving a card, deleting app data or turning off sharing does not erase that history. Old entries are snapshots, not current status.

Use `/ideas` for open cards, `/ideas latest` for the newest recording, `/ideas pending` for processing issues or unfinished work, `/ideas questions`, `/ideas research`, `/ideas archive`, or `/ideas show ID`. `/ideas decide ID --decision later` records a private proposal, viewable with `/ideas decisions`. Proposals do not change the phone app or start work. To include a card in the daily briefing, explicitly share it on the phone. Only open shared cards are eligible.

### Optional setup on an existing installation

Run from `server/` on a single-owner host with default-profile Hermes, its persistence API and the paths in the units. Review the destination before installing. The sync backfills all processed recordings, including historical ones. No additional model calls are needed for mirroring.

```bash
install -Dm600 ideas/SKILL.md "$HOME/.hermes/skills/ideas/SKILL.md"
install -m600 deploy/ideainbox-thread.{service,timer} "$HOME/.config/systemd/user/"
systemctl --user daemon-reload
systemctl --user start ideainbox-thread.service
hermes sessions pin "$(.venv/bin/python -c 'import idea_thread; print(idea_thread.thread_id("data/idea-inbox.sqlite3"))')"
systemctl --user enable --now ideainbox-thread.timer
```

Check `journalctl --user -u ideainbox-thread.service -n 8` for recent runs. Zero new records is normal after catch-up. The timer retries independently of the recording worker. To pause future copies without interrupting recording, stop `ideainbox-thread.timer` and `ideainbox-thread.service`. The optional briefing uses Paperband's `untrusted_evidence.idea_ballot`, not the private conversation.

## Verify a running installation

From the repository root:

```bash
cd server
uv pip check --python .venv/bin/python
.venv/bin/python -m unittest discover -s .
systemctl --user is-active ideainbox.service ideainbox-bridge.service ideainbox-worker.timer
journalctl --user -u ideainbox-worker.service -n 8 --no-pager
```

The worker is a **oneshot** service. It normally shows `inactive` between successful runs. Look for a recent completion, a running timer, and a backlog that drains. On the phone, use **Test connection** and replay a synced recording. Neither action tests the watch relay.

For an end-to-end test without inserting a recording into your inbox, run this from `server/`. It sends synthetic text to the configured model and uses a temporary database:

```bash
export IDEA_HERMES_CWD="$HOME/.hermes/hermes-agent"
export IDEA_HERMES_PYTHON="$IDEA_HERMES_CWD/venv/bin/python"
export HERMES_HOME="$HOME/.hermes"
.venv/bin/python idea_smoke.py
```

Expect `201` on first upload, `200` on replay, one transcript and one shared preview. This does not publish a briefing.

## One-time migration from Hermes cron storage

Run from `~/apps/IdeaInbox/server` as the deployment user, not root. Use only with the original systemd user units, `IDEA_HOST` in the bridge unit, and Paperband’s updated reader. Do not run on a fresh or already migrated installation. This is not an update command.

```bash
bash deploy/prepare.sh && .venv/bin/python deploy/migrate.py
```

Preparation installs only into `.venv`, runs tests and a synthetic remote-model probe. The migration waits for an idle worker, briefly pauses uploads, verifies a SQLite backup, installs systemd user overrides, and checks local and external status. The existing base units and tunnel must already exist. On failure check the printed recovery directory and `journalctl --user -u ideainbox.service -u ideainbox-worker.service -u ideainbox-bridge.service`. Do not rerun over a partially moved database. Keep `~/.local/state/ideainbox-backups/` private.

`data/`, `config/`, `tmp/`, `.env` and `.venv/` are local only. Never use `git clean -x` or replace the working tree without backing up private data first. The worker runs transcription in the project venv; only its interpretation subprocess uses `IDEA_HERMES_PYTHON` with `IDEA_HERMES_CWD` pointing to the existing Hermes installation. Never install or uninstall packages from that interpreter for this project.

## Requirements

This server is independent of Paperband. Its optional briefing consumer reads only shared cards. Use an ignored private directory (0700, umask 077). `DB` denotes a dedicated SQLite file there. `SERVER` denotes this directory. Use the project venv for the API, bridge and worker. Use the default Hermes profile for interpretation. Local faster-whisper base must be cached. Python 3.11+, Linux, prlimit, ffprobe and ffmpeg required. The live smoke also uses ffmpeg flite and the currently configured default OpenAI Codex model.

## Paired releases

Ship Android API changes and their server handlers in the same revision. Deploy the compatible server before installing the app. `idea_ingest.py` owns the API; `idea_bridge.py` forwards authenticated `/v1/` requests to loopback without feature switches or a second endpoint list. Keep admin-only functions outside this namespace. The existing `IDEA_UPLOAD_TOKEN` is a **full private inbox credential**, including audio, sync and edits. Never distribute it as a write-only token.

The bridge requires `aiohttp` 3.14.3 and the host-specific `IDEA_HOST` and `IDEA_BRIDGE_IP` environment settings. Bind only on the private tunnel network. Run `python -m unittest discover -s server` from the repository root in the bridge environment. Verify the public list, detail and audio endpoints and reject unauthenticated calls before rolling out the client.

## Local setup for development

From `server/` with `uv` installed:

```bash
umask 077
uv venv --python 3.11 .venv
uv pip install --python .venv/bin/python -r requirements.txt
export SERVER="$PWD" DB="$PWD/data/idea-inbox.sqlite3" CONTEXT="$PWD/config/context.txt"
mkdir -p data config tmp
```

Use the Hermes variables above when running the worker manually. Keep credentials in a protected service environment file, not the shell history. The deployment overrides in `deploy/` extend existing units; they are not standalone service files.

## Private operator workflow

1. Supply `IDEA_UPLOAD_TOKEN` from a protected service secret (dedicated random URL-safe token, minimum 32 characters, never in arguments). `"$SERVER/.venv/bin/python" "$SERVER/idea_ingest.py" --db "$DB"` listens on 127.0.0.1:8787. No debug HTTP endpoint should be internet-facing. Require TLS, proxy request limits and rate limiting before pairing Android. Authenticated endpoints (all `Authorization: Bearer <IDEA_UPLOAD_TOKEN>`):
   - `PUT /v1/ideas/<lowercase UUID>` — raw `audio/mp4`, `X-Idea-Source: watch` or `phone`, `X-Captured-At` UTC `Z`. Cap 10 MiB / 305 seconds. Never replaces a conflicting UUID.
   - `GET /v1/status` — queue and open-card counts for mobile connection diagnostics.
   - `GET /v1/ideas?limit=150`, `GET /v1/ideas/<uuid>`, `GET /v1/ideas/<uuid>/audio` — syncs capture status, local Whisper transcripts, Hermes idea cards, and on-demand audio playback to the paired phone.
   - `POST /v1/ideas/<uuid>/retry` — re-queues a `failed` or `needs_review` transcript for the next worker tick.
   - `POST /v1/cards/<card_id>/answer|archive|reopen|share|unshare` — answers clarification questions (queuing `revisit` for the next worker tick), archives/restores cards, or toggles Paperband briefing opt-in from the mobile app.
2. `"$SERVER/.venv/bin/python" "$SERVER/idea_worker.py" "$DB" --context "$CONTEXT"` processes a bounded batch. CONTEXT is a short reviewed text file, not a credential or a raw session dump. Refresh dated project facts on change. Worker rereads per run. Use one scheduler only. Monitor nonzero exit, old unprocessed captures, failed/needs_review counts and missing worker ticks independently. No timer installed by this change.
3. `"$SERVER/.venv/bin/python" "$SERVER/idea_session.py" "$DB" list` displays private notes locally. Same prefix with `answer --id FULL_ID` reads clarification from stdin; run worker again to revise. `archive --id FULL_ID` retires a card. `share --id FULL_ID` opts in a title and question to briefing input; subsequent clarification resets sharing. IDs in previews are abbreviated, not CLI keys.
4. Paperband reads `~/apps/IdeaInbox/server/data/idea-inbox.sqlite3` after migration and falls back to the old cron state path before cutover. Use a different DB during testing. The current input is a preview, not confirmation that the briefing renderer includes it. Before scheduling, verify authoring prompt and delivery deduplication. Unshared cards remain private. A dedicated logical session ID is stored per database; continuity comes from structured records and supplied context, not automatic access to all chats. Model tools and automatic memory are disabled. Research produces a proposed plan, not external browsing. No task execution.

## Privacy / release gates

Watch relay is opt-in and may use Google cloud synchronization. Audio and transcripts are retained in SQLite; agree retention and cleanup before real use. Only speech recognition is local. Transcript, context, corrections and recent titles go to the configured remote model. Validate a physical paired transfer and account DM before relying on either. Do not clear application data with notes pending. Stop worker and ingest to suspend; preserve DB/WAL and pending files. Revert the input change separately if necessary.