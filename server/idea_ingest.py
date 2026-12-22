#!/usr/bin/env python3
"""Private loopback ingest and sync endpoint for M4A idea captures.

This module deliberately contains no production service configuration.  Its CLI
binds only to 127.0.0.1 and retains bearer authentication so it can sit behind
an authenticated TLS reverse proxy without becoming an unauthenticated listener.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import math
import os
import re
import sqlite3
import subprocess
import tempfile
import threading
import urllib.parse
import uuid
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_AUDIO_BYTES = 10 * 1024 * 1024
MAX_JSON_BYTES = 16 * 1024
MAX_DURATION_SECONDS = 305
MAX_FFPROBE_SECONDS = 5
MAX_REQUEST_SECONDS = 15
DEFAULT_LIST_LIMIT = 150
MAX_LIST_LIMIT = 500
UTC_TIMESTAMP_FORMAT = "%Y-%m-%dT%H:%M:%SZ"
CARD_ID_RE = re.compile(r"^[a-f0-9]{8,64}$")


def _utc_now() -> str:
    return datetime.now(timezone.utc).strftime(UTC_TIMESTAMP_FORMAT)


def _parse_captured_at(value: str | None) -> str:
    if not value:
        raise ValueError("X-Captured-At is required")
    if not value.endswith("Z"):
        raise ValueError("X-Captured-At must be an ISO-8601 UTC timestamp ending in Z")
    try:
        parsed = datetime.fromisoformat(value[:-1] + "+00:00")
    except ValueError as exc:
        raise ValueError("X-Captured-At must be ISO-8601") from exc
    if parsed.tzinfo is None or parsed.utcoffset() != timezone.utc.utcoffset(parsed):
        raise ValueError("X-Captured-At must be UTC")
    return parsed.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


def _canonical_uuid(identifier: str) -> str:
    parsed_id = uuid.UUID(identifier)
    if str(parsed_id) != identifier:
        raise ValueError("identifier must be canonical lowercase UUID")
    return identifier


def validate_m4a(audio: bytes) -> None:
    """Reject non-AAC/MP4 data and unreasonably long media before it is stored."""
    if not audio or len(audio) > MAX_AUDIO_BYTES:
        raise ValueError("audio body must be between 1 byte and 10 MiB")

    fd, name = tempfile.mkstemp(prefix="idea-inbox-", suffix=".m4a")
    try:
        with os.fdopen(fd, "wb") as media_file:
            os.chmod(name, 0o600)
            media_file.write(audio)
            media_file.flush()
            os.fsync(media_file.fileno())
        ffprobe_cmd = [
            "ffprobe", "-protocol_whitelist", "file", "-f", "mov", "-v", "error", "-show_entries",
            "format=format_name,duration,size:stream=codec_type,codec_name",
            "-of", "json", name,
        ]
        if os.name != "nt":
            ffprobe_cmd = ["prlimit", "--cpu=2", "--as=268435456", "--nofile=32", "--", *ffprobe_cmd]
        result = subprocess.run(
            ffprobe_cmd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=MAX_FFPROBE_SECONDS,
            check=False,
        )
        if result.returncode != 0:
            raise ValueError("body is not valid media")
        try:
            metadata = json.loads(result.stdout)
            fmt = metadata["format"]
            duration = float(fmt["duration"])
            streams = metadata["streams"]
        except (KeyError, TypeError, ValueError, json.JSONDecodeError) as exc:
            raise ValueError("media metadata is invalid") from exc
        format_names = set(str(fmt.get("format_name", "")).split(","))
        if not {"mp4", "m4a"}.intersection(format_names):
            raise ValueError("media must be an MP4/M4A container")
        if not math.isfinite(duration) or duration <= 0 or duration > MAX_DURATION_SECONDS:
            raise ValueError("media duration is outside permitted bounds")
        if len(streams) != 1 or streams[0].get("codec_type") != "audio" or streams[0].get("codec_name") != "aac":
            raise ValueError("media must contain exactly one AAC audio stream")
    except (subprocess.TimeoutExpired, OSError) as exc:
        raise ValueError("media validation failed") from exc
    finally:
        try:
            os.unlink(name)
        except FileNotFoundError:
            pass


def _initialize_database(db_path: str) -> None:
    Path(db_path).parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(db_path)
    try:
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA synchronous=FULL")
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS captures (
                id TEXT PRIMARY KEY,
                audio BLOB NOT NULL,
                source TEXT NOT NULL,
                captured_at TEXT NOT NULL,
                received_at TEXT NOT NULL,
                sha256 TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS transcripts (
                id TEXT PRIMARY KEY,
                text TEXT,
                status TEXT NOT NULL,
                language TEXT,
                attempts INTEGER NOT NULL DEFAULT 0,
                error_kind TEXT,
                transcribed_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
                CHECK (status IN ('ready', 'needs_review', 'failed'))
            );
            CREATE TABLE IF NOT EXISTS idea_session(
                singleton INTEGER PRIMARY KEY CHECK(singleton=1),
                name TEXT
            );
            CREATE TABLE IF NOT EXISTS idea_batches(capture TEXT PRIMARY KEY);
            CREATE TABLE IF NOT EXISTS ideas(
                id TEXT PRIMARY KEY,
                capture TEXT,
                quote TEXT,
                title TEXT,
                mode TEXT,
                question TEXT,
                finding TEXT,
                plan TEXT,
                state TEXT,
                shared INTEGER DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS idea_revisions(item TEXT, prior TEXT, answer TEXT);
            """
        )
        columns = {row[1] for row in conn.execute("PRAGMA table_info(transcripts)")}
        for name, definition in (
            ("attempts", "INTEGER NOT NULL DEFAULT 0"),
            ("error_kind", "TEXT"),
            ("transcribed_at", "TEXT"),
        ):
            if name not in columns:
                conn.execute(f"ALTER TABLE transcripts ADD COLUMN {name} {definition}")
        conn.commit()
    finally:
        conn.close()


def _serialize_captures(conn: sqlite3.Connection, capture_id: str | None = None,
                        limit: int = DEFAULT_LIST_LIMIT) -> list[dict[str, object]]:
    where = "WHERE c.id = ?" if capture_id else ""
    params: tuple[object, ...] = (capture_id, 1) if capture_id else (limit,)
    rows = conn.execute(
        f"""
        SELECT c.id, c.source, c.captured_at, c.received_at, LENGTH(c.audio),
               t.text, t.status, t.language, t.error_kind, t.transcribed_at,
               EXISTS(SELECT 1 FROM idea_batches b WHERE b.capture = c.id)
          FROM captures AS c
          LEFT JOIN transcripts AS t ON t.id = c.id
          {where}
         ORDER BY c.captured_at DESC, c.id DESC
         LIMIT ?
        """,
        params,
    ).fetchall()
    if not rows:
        return []
    ids = [r[0] for r in rows]
    placeholders = ",".join("?" for _ in ids)
    cards_by_capture: dict[str, list[dict[str, object]]] = {cid: [] for cid in ids}
    card_rows = conn.execute(
        f"""
        SELECT id, capture, quote, title, mode, question, finding, plan, state, shared
          FROM ideas
         WHERE capture IN ({placeholders})
         ORDER BY rowid ASC
        """,
        ids,
    ).fetchall()
    for cid, cap, quote, title, mode, question, finding, plan, state, shared in card_rows:
        if cap in cards_by_capture:
            cards_by_capture[cap].append({
                "id": cid,
                "quote": quote or "",
                "title": title or "",
                "mode": mode or "investigate",
                "question": question or "",
                "finding": finding or "",
                "plan": plan or "",
                "state": state or "open",
                "shared": bool(shared),
            })

    result: list[dict[str, object]] = []
    for (cid, source, captured_at, received_at, audio_bytes,
         t_text, t_status, t_lang, t_err, t_at, batched) in rows:
        cards = cards_by_capture.get(cid, [])
        if cards:
            stage = "interpreted"
        elif batched:
            stage = "ignored"
        elif t_status == "ready":
            stage = "transcribed"
        elif t_status == "needs_review":
            stage = "needs_review"
        elif t_status == "failed":
            stage = "failed"
        else:
            stage = "received"
        transcript_obj = None
        if t_status is not None:
            transcript_obj = {
                "status": t_status,
                "text": t_text or "",
                "language": t_lang,
                "error_kind": t_err,
                "transcribed_at": t_at,
            }
        result.append({
            "id": cid,
            "source": source,
            "captured_at": captured_at,
            "received_at": received_at,
            "audio_bytes": int(audio_bytes or 0),
            "stage": stage,
            "transcript": transcript_obj,
            "cards": cards,
        })
    return result


class _IdeaIngestHandler(BaseHTTPRequestHandler):
    server: "IdeaIngestServer"
    protocol_version = "HTTP/1.1"

    def setup(self) -> None:
        super().setup()
        self._body_consumed = False
        self.connection.settimeout(MAX_REQUEST_SECONDS)

    def log_message(self, _format: str, *_args: object) -> None:
        return  # Audio metadata and bearer tokens must not enter HTTP logs.

    def _drain_small_unread_body(self) -> None:
        if getattr(self, "_body_consumed", False):
            return
        self._body_consumed = True
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except (TypeError, ValueError):
            return
        if 0 < length <= 65536:
            try:
                self.connection.settimeout(0.25)
                self.rfile.read(length)
            except OSError:
                pass

    def _respond_bytes(self, code: int, content_type: str, body: bytes) -> None:
        if code >= 400:
            self._drain_small_unread_body()
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.close_connection = True
        self.end_headers()
        self.wfile.write(body)
        self.wfile.flush()

    def _respond(self, code: int, payload: dict[str, object]) -> None:
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self._respond_bytes(code, "application/json; charset=utf-8", body)

    def _error(self, code: int, message: str) -> None:
        self._respond(code, {"error": message})

    def _authorize(self) -> bool:
        expected_auth = "Bearer " + self.server.token
        if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), expected_auth.encode()):
            self._error(HTTPStatus.UNAUTHORIZED, "unauthorized")
            return False
        return True

    def _read_json_body(self) -> dict[str, object] | None:
        if self.headers.get("Transfer-Encoding"):
            self._error(HTTPStatus.LENGTH_REQUIRED, "chunked requests are not accepted")
            return None
        raw_len = self.headers.get("Content-Length", "0")
        try:
            length = int(raw_len)
            if str(length) != raw_len or not 0 <= length <= MAX_JSON_BYTES:
                raise ValueError
        except (TypeError, ValueError):
            self._error(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "JSON body must be 0 through 16 KiB")
            return None
        if length == 0:
            self._body_consumed = True
            return {}
        try:
            self._body_consumed = True
            raw = self.rfile.read(length)
        except (OSError, TimeoutError):
            self._error(HTTPStatus.REQUEST_TIMEOUT, "request body timed out")
            return None
        if len(raw) != length:
            self._error(HTTPStatus.BAD_REQUEST, "incomplete request body")
            return None
        try:
            parsed = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._error(HTTPStatus.BAD_REQUEST, "body must be valid UTF-8 JSON")
            return None
        if not isinstance(parsed, dict):
            self._error(HTTPStatus.BAD_REQUEST, "JSON root must be an object")
            return None
        return parsed

    def do_GET(self) -> None:
        if "#" in self.path:
            self._error(HTTPStatus.NOT_FOUND, "not found")
            return
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path
        if not self._authorize():
            return

        if path == "/v1/status":
            if parsed.query:
                self._error(HTTPStatus.BAD_REQUEST, "unexpected query string")
                return
            conn = sqlite3.connect(self.server.db_path)
            try:
                total = conn.execute("SELECT COUNT(*) FROM captures").fetchone()[0]
                unprocessed = conn.execute(
                    "SELECT COUNT(*) FROM captures c WHERE NOT EXISTS(SELECT 1 FROM idea_batches b WHERE b.capture=c.id)"
                ).fetchone()[0]
                t_counts = dict(conn.execute("SELECT status, COUNT(*) FROM transcripts GROUP BY status").fetchall())
                open_cards = conn.execute("SELECT COUNT(*) FROM ideas WHERE state='open'").fetchone()[0]
                clarifications = conn.execute(
                    "SELECT COUNT(*) FROM ideas WHERE state='open' AND question<>''"
                ).fetchone()[0]
            except sqlite3.Error:
                self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "storage query failed")
                return
            finally:
                conn.close()
            self._respond(HTTPStatus.OK, {
                "status": "ok",
                "server_time": _utc_now(),
                "counts": {
                    "captures": total,
                    "unprocessed": unprocessed,
                    "ready": t_counts.get("ready", 0),
                    "needs_review": t_counts.get("needs_review", 0),
                    "failed": t_counts.get("failed", 0),
                    "open_cards": open_cards,
                    "clarifications": clarifications,
                },
            })
            return

        if path == "/v1/ideas":
            limit = DEFAULT_LIST_LIMIT
            if parsed.query:
                qs = urllib.parse.parse_qs(parsed.query, strict_parsing=False)
                if set(qs.keys()) - {"limit"} or len(qs.get("limit", [])) > 1:
                    self._error(HTTPStatus.BAD_REQUEST, "only single limit query parameter is supported")
                    return
                if "limit" in qs:
                    try:
                        limit = int(qs["limit"][0])
                        if not 1 <= limit <= MAX_LIST_LIMIT:
                            raise ValueError
                    except ValueError:
                        self._error(HTTPStatus.BAD_REQUEST, f"limit must be 1 through {MAX_LIST_LIMIT}")
                        return
            conn = sqlite3.connect(self.server.db_path)
            try:
                captures = _serialize_captures(conn, limit=limit)
            except sqlite3.Error:
                self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "storage query failed")
                return
            finally:
                conn.close()
            self._respond(HTTPStatus.OK, {
                "status": "ok",
                "server_time": _utc_now(),
                "captures": captures,
            })
            return

        prefix = "/v1/ideas/"
        if path.startswith(prefix) and not parsed.query:
            tail = path[len(prefix):]
            if tail.endswith("/audio"):
                raw_id = tail[:-len("/audio")]
                try:
                    identifier = _canonical_uuid(raw_id)
                except ValueError:
                    self._error(HTTPStatus.BAD_REQUEST, "path must contain a canonical lowercase UUID")
                    return
                conn = sqlite3.connect(self.server.db_path)
                try:
                    row = conn.execute("SELECT audio FROM captures WHERE id = ?", (identifier,)).fetchone()
                except sqlite3.Error:
                    self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "storage query failed")
                    return
                finally:
                    conn.close()
                if row is None or not isinstance(row[0], (bytes, bytearray)):
                    self._error(HTTPStatus.NOT_FOUND, "capture not found")
                    return
                self._respond_bytes(HTTPStatus.OK, "audio/mp4", bytes(row[0]))
                return

            try:
                identifier = _canonical_uuid(tail)
            except ValueError:
                self._error(HTTPStatus.BAD_REQUEST, "path must end with a canonical lowercase UUID")
                return
            conn = sqlite3.connect(self.server.db_path)
            try:
                items = _serialize_captures(conn, capture_id=identifier, limit=1)
            except sqlite3.Error:
                self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "storage query failed")
                return
            finally:
                conn.close()
            if not items:
                self._error(HTTPStatus.NOT_FOUND, "capture not found")
                return
            self._respond(HTTPStatus.OK, items[0])
            return

        self._error(HTTPStatus.NOT_FOUND, "not found")

    def do_POST(self) -> None:
        if "?" in self.path or "#" in self.path:
            self._error(HTTPStatus.NOT_FOUND, "not found")
            return
        if not self._authorize():
            return
        payload = self._read_json_body()
        if payload is None:
            return

        retry_prefix = "/v1/ideas/"
        if self.path.startswith(retry_prefix) and self.path.endswith("/retry"):
            raw_id = self.path[len(retry_prefix):-len("/retry")]
            try:
                identifier = _canonical_uuid(raw_id)
            except ValueError:
                self._error(HTTPStatus.BAD_REQUEST, "path must contain a canonical lowercase UUID")
                return
            with self.server.database_lock:
                conn = sqlite3.connect(self.server.db_path)
                try:
                    conn.execute("PRAGMA synchronous=FULL")
                    exists = conn.execute("SELECT 1 FROM captures WHERE id = ?", (identifier,)).fetchone()
                    if exists is None:
                        self._error(HTTPStatus.NOT_FOUND, "capture not found")
                        return
                    deleted = conn.execute(
                        "DELETE FROM transcripts WHERE id = ? AND status IN ('failed', 'needs_review')",
                        (identifier,),
                    ).rowcount
                    conn.commit()
                except sqlite3.Error:
                    self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "durable storage failed")
                    return
                finally:
                    conn.close()
            self._respond(HTTPStatus.OK, {
                "id": identifier,
                "status": "queued_retry" if deleted else "unchanged",
            })
            return

        cards_prefix = "/v1/cards/"
        if self.path.startswith(cards_prefix):
            parts = self.path[len(cards_prefix):].split("/")
            if len(parts) != 2:
                self._error(HTTPStatus.NOT_FOUND, "not found")
                return
            card_id, action = parts
            if not CARD_ID_RE.fullmatch(card_id) or action not in {"answer", "archive", "reopen", "share", "unshare"}:
                self._error(HTTPStatus.BAD_REQUEST, "invalid card identifier or action")
                return

            with self.server.database_lock:
                conn = sqlite3.connect(self.server.db_path)
                try:
                    conn.execute("PRAGMA synchronous=FULL")
                    cur = conn.execute(
                        "SELECT id, capture, quote, title, mode, question, finding, plan, state, shared FROM ideas WHERE id = ?",
                        (card_id,),
                    )
                    row = cur.fetchone()
                    if row is None:
                        self._error(HTTPStatus.NOT_FOUND, "card not found")
                        return
                    cols = [d[0] for d in cur.description]
                    card = dict(zip(cols, row))
                    state = card["state"]
                    shared = bool(card["shared"])

                    if action == "answer":
                        answer_text = payload.get("answer")
                        if not isinstance(answer_text, str) or not answer_text.strip() or len(answer_text) > 2000:
                            self._error(HTTPStatus.BAD_REQUEST, "answer must be 1 through 2000 characters")
                            return
                        if state != "open":
                            self._error(HTTPStatus.CONFLICT, "only open cards can be answered")
                            return
                        conn.execute(
                            "INSERT INTO idea_revisions (item, prior, answer) VALUES (?, ?, ?)",
                            (card_id, json.dumps(card, ensure_ascii=False), answer_text.strip()),
                        )
                        conn.execute("UPDATE ideas SET state = 'revisit', shared = 0 WHERE id = ?", (card_id,))
                        conn.commit()
                        state, shared = "revisit", False
                    elif action == "archive":
                        conn.execute("UPDATE ideas SET state = 'archived', shared = 0 WHERE id = ?", (card_id,))
                        conn.commit()
                        state, shared = "archived", False
                    elif action == "reopen":
                        if state == "archived":
                            conn.execute("UPDATE ideas SET state = 'open', shared = 0 WHERE id = ?", (card_id,))
                            conn.commit()
                            state, shared = "open", False
                    elif action == "share":
                        if state != "open":
                            self._error(HTTPStatus.CONFLICT, "only open cards can be shared")
                            return
                        conn.execute("UPDATE ideas SET shared = 1 WHERE id = ? AND state = 'open'", (card_id,))
                        conn.commit()
                        shared = True
                    elif action == "unshare":
                        conn.execute("UPDATE ideas SET shared = 0 WHERE id = ?", (card_id,))
                        conn.commit()
                        shared = False
                except sqlite3.Error:
                    self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "durable storage failed")
                    return
                finally:
                    conn.close()
            self._respond(HTTPStatus.OK, {"id": card_id, "state": state, "shared": shared})
            return

        self._error(HTTPStatus.NOT_FOUND, "not found")

    def do_PUT(self) -> None:
        prefix = "/v1/ideas/"
        if not self.path.startswith(prefix) or "?" in self.path or "#" in self.path:
            self._error(HTTPStatus.NOT_FOUND, "not found")
            return
        identifier = self.path[len(prefix):]
        try:
            _canonical_uuid(identifier)
        except ValueError:
            self._error(HTTPStatus.BAD_REQUEST, "path must end with a canonical lowercase UUID")
            return
        if not self._authorize():
            return
        if self.headers.get("Content-Type") != "audio/mp4":
            self._error(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, "Content-Type must be audio/mp4")
            return
        if self.headers.get("Transfer-Encoding"):
            self._error(HTTPStatus.LENGTH_REQUIRED, "chunked requests are not accepted")
            return
        try:
            length = int(self.headers["Content-Length"])
            if str(length) != self.headers["Content-Length"] or not 0 < length <= MAX_AUDIO_BYTES:
                raise ValueError
        except (KeyError, TypeError, ValueError):
            self._error(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "Content-Length must be 1 through 10 MiB")
            return
        if self.headers.get("X-Idea-Source") not in {"watch", "phone"}:
            self._error(HTTPStatus.BAD_REQUEST, "X-Idea-Source must be watch or phone")
            return
        try:
            captured_at = _parse_captured_at(self.headers.get("X-Captured-At"))
        except ValueError as exc:
            self._error(HTTPStatus.BAD_REQUEST, str(exc))
            return
        try:
            self._body_consumed = True
            audio = self.rfile.read(length)
        except (OSError, TimeoutError):
            self._error(HTTPStatus.REQUEST_TIMEOUT, "request body timed out")
            return
        if len(audio) != length:
            self._error(HTTPStatus.BAD_REQUEST, "incomplete request body")
            return
        try:
            validate_m4a(audio)
        except ValueError as exc:
            self._error(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, str(exc))
            return

        digest = hashlib.sha256(audio).hexdigest()
        received_at = _utc_now()
        with self.server.database_lock:
            conn: sqlite3.Connection | None = None
            try:
                conn = sqlite3.connect(self.server.db_path)
                conn.execute("PRAGMA synchronous=FULL")
                existing = conn.execute("SELECT sha256 FROM captures WHERE id = ?", (identifier,)).fetchone()
                if existing is None:
                    conn.execute(
                        "INSERT INTO captures (id, audio, source, captured_at, received_at, sha256) VALUES (?, ?, ?, ?, ?, ?)",
                        (identifier, audio, self.headers["X-Idea-Source"], captured_at, received_at, digest),
                    )
                    conn.commit()  # Commit before a 201 response is emitted.
                    code = HTTPStatus.CREATED
                elif hmac.compare_digest(existing[0], digest):
                    code = HTTPStatus.OK
                else:
                    self._error(HTTPStatus.CONFLICT, "capture id is already associated with different audio")
                    return
            except sqlite3.Error:
                self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "durable storage failed")
                return
            finally:
                if conn is not None:
                    conn.close()
        self._respond(code, {"id": identifier, "status": "received"})


class IdeaIngestServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(self, db_path: str, token: str, port: int) -> None:
        self.db_path = str(db_path)
        self.token = token
        self.database_lock = threading.Lock()
        _initialize_database(self.db_path)
        super().__init__(("127.0.0.1", port), _IdeaIngestHandler)


def make_server(db_path: str, token: str, port: int = 0) -> IdeaIngestServer:
    """Return an unstarted localhost-only server; port=0 selects an ephemeral port."""
    if not token:
        raise ValueError("token must not be empty")
    return IdeaIngestServer(db_path, token, port)


def main() -> None:
    parser = argparse.ArgumentParser(description="Loopback-only private M4A idea ingest and sync API")
    parser.add_argument("--db", required=True, help="private SQLite database path")
    parser.add_argument("--port", type=int, default=8787)
    args = parser.parse_args()
    os.umask(0o077)
    token = os.environ.pop("IDEA_UPLOAD_TOKEN", "")
    if not token.isascii() or len(token) < 32 or not token.isprintable() or " " in token:
        parser.error("set a dedicated IDEA_UPLOAD_TOKEN of at least 32 printable characters")
    server = make_server(args.db, token, args.port)
    print(f"idea ingest listening on http://127.0.0.1:{server.server_port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
