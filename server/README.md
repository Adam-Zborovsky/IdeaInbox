# Idea Inbox — private pilot

No automatic installation. This server is independent of Paperband. Its optional briefing consumer reads only shared cards. Use a private directory (0700, umask 077) outside Git. `DB` denotes a dedicated SQLite file there. `SERVER` denotes this directory. Run the session/worker under the default profile, from the Hermes installation directory with its venv Python. Local faster-whisper base must be cached. Python 3.11+, Linux, prlimit, ffprobe and ffmpeg required. The live smoke also uses ffmpeg flite and the currently configured default OpenAI Codex model.

## Paired releases

Ship Android API changes and their server handlers in the same revision. Deploy the compatible server before installing the app. `idea_ingest.py` owns the API; `idea_bridge.py` forwards authenticated `/v1/` requests to loopback without feature switches or a second endpoint list. Keep admin-only functions outside this namespace. The existing `IDEA_UPLOAD_TOKEN` is a **full private inbox credential**, including audio, sync and edits. Never distribute it as a write-only token.

The bridge requires `aiohttp` 3.14.3 and the host-specific `IDEA_HOST` and `IDEA_BRIDGE_IP` environment settings. Bind only on the private tunnel network. Run `python -m unittest discover -s server` from the repository root in the bridge environment. Verify the public list, detail and audio endpoints and reject unauthenticated calls before rolling out the client.

## Verify first

From `server/`: `python3 -m unittest test_idea_ingest test_idea_transcribe test_idea_session`. From Hermes installation: `./venv/bin/python "$SERVER/idea_smoke.py"`. Smoke uses synthetic speech, a disposable loopback server and temporary DB. The remote model sees synthetic text; no real publication. Expect 201 followed by 200, one transcript and one ballot title, no duplicate.

## Private operator workflow

1. Supply `IDEA_UPLOAD_TOKEN` from a protected service secret (dedicated random URL-safe token, minimum 32 characters, never in arguments). `python3 "$SERVER/idea_ingest.py" --db "$DB"` listens on 127.0.0.1:8787. No debug HTTP endpoint should be internet-facing. Require TLS, proxy request limits and rate limiting before pairing Android. Authenticated endpoints (all `Authorization: Bearer <IDEA_UPLOAD_TOKEN>`):
   - `PUT /v1/ideas/<lowercase UUID>` — raw `audio/mp4`, `X-Idea-Source: watch` or `phone`, `X-Captured-At` UTC `Z`. Cap 10 MiB / 305 seconds. Never replaces a conflicting UUID.
   - `GET /v1/status` — queue and open-card counts for mobile connection diagnostics.
   - `GET /v1/ideas?limit=150`, `GET /v1/ideas/<uuid>`, `GET /v1/ideas/<uuid>/audio` — syncs capture status, local Whisper transcripts, Hermes idea cards, and on-demand audio playback to the paired phone.
   - `POST /v1/ideas/<uuid>/retry` — re-queues a `failed` or `needs_review` transcript for the next worker tick.
   - `POST /v1/cards/<card_id>/answer|archive|reopen|share|unshare` — answers clarification questions (queuing `revisit` for the next worker tick), archives/restores cards, or toggles Paperband briefing opt-in from the mobile app.
2. `./venv/bin/python "$SERVER/idea_worker.py" "$DB" --context "$CONTEXT"` processes a bounded batch. CONTEXT is a short reviewed text file, not a credential or a raw session dump. Refresh dated project facts on change. Worker rereads per run. Use one scheduler only. Monitor nonzero exit, old unprocessed captures, failed/needs_review counts and missing worker ticks independently. No timer installed by this change.
3. `./venv/bin/python "$SERVER/idea_session.py" "$DB" list` displays private notes locally. Same prefix with `answer --id FULL_ID` reads clarification from stdin; run worker again to revise. `archive --id FULL_ID` retires a card. `share --id FULL_ID` opts in a title and question to briefing input; subsequent clarification resets sharing. IDs in previews are abbreviated, not CLI keys.
4. Only the dedicated file `~/.hermes/cron/state/idea-inbox.sqlite3` is considered by Paperband’s optional `today()` reader. Use a different DB during testing. The current input is a preview, not confirmation that the briefing renderer includes it. Before scheduling, verify authoring prompt and delivery deduplication. Unshared cards remain private. A dedicated logical session ID is stored per database; continuity comes from structured records and supplied context, not automatic access to all chats. Model tools and automatic memory are disabled. Research produces a proposed plan, not external browsing. No task execution.

## Privacy / release gates

Watch relay is opt-in and may use Google cloud synchronization. Audio and transcripts are retained in SQLite; agree retention and cleanup before real use. Only speech recognition is local. Transcript, context, corrections and recent titles go to the configured remote model. Validate a physical paired transfer and account DM before relying on either. Do not clear application data with notes pending. Stop worker and ingest to suspend; preserve DB/WAL and pending files. Revert the input change separately if necessary.