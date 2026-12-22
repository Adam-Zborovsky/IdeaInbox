#!/usr/bin/env python3
"""Private loopback ingest endpoint for M4A idea captures.

This module deliberately contains no production service configuration.  Its CLI
binds only to 127.0.0.1 and retains bearer authentication so it can sit behind
a future authenticated reverse proxy without becoming a public listener.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import math
import os
import sqlite3
import subprocess
import tempfile
import threading
import uuid
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_AUDIO_BYTES = 10 * 1024 * 1024
MAX_DURATION_SECONDS = 305
MAX_FFPROBE_SECONDS = 5
MAX_REQUEST_SECONDS = 15
UTC_TIMESTAMP_FORMAT = "%Y-%m-%dT%H:%M:%SZ"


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
        result = subprocess.run(
            [
                "prlimit", "--cpu=2", "--as=268435456", "--nofile=32", "--",
                "ffprobe", "-protocol_whitelist", "file", "-f", "mov", "-v", "error", "-show_entries",
                "format=format_name,duration,size:stream=codec_type,codec_name",
                "-of", "json", name,
            ],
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
        conn.execute(
            """CREATE TABLE IF NOT EXISTS captures (
                id TEXT PRIMARY KEY,
                audio BLOB NOT NULL,
                source TEXT NOT NULL,
                captured_at TEXT NOT NULL,
                received_at TEXT NOT NULL,
                sha256 TEXT NOT NULL
            )"""
        )
        conn.commit()
    finally:
        conn.close()


class _IdeaIngestHandler(BaseHTTPRequestHandler):
    server: "IdeaIngestServer"
    protocol_version = "HTTP/1.1"

    def setup(self) -> None:
        super().setup()
        self.connection.settimeout(MAX_REQUEST_SECONDS)

    def log_message(self, _format: str, *_args: object) -> None:
        return  # Audio metadata and bearer tokens must not enter HTTP logs.

    def _respond(self, code: int, payload: dict[str, str]) -> None:
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.close_connection = True
        self.end_headers()
        self.wfile.write(body)

    def _error(self, code: int, message: str) -> None:
        self._respond(code, {"error": message})

    def do_PUT(self) -> None:
        prefix = "/v1/ideas/"
        if not self.path.startswith(prefix) or "?" in self.path or "#" in self.path:
            self._error(HTTPStatus.NOT_FOUND, "not found")
            return
        identifier = self.path[len(prefix):]
        try:
            parsed_id = uuid.UUID(identifier)
            if str(parsed_id) != identifier:
                raise ValueError
        except ValueError:
            self._error(HTTPStatus.BAD_REQUEST, "path must end with a canonical lowercase UUID")
            return
        expected_auth = "Bearer " + self.server.token
        if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), expected_auth.encode()):
            self._error(HTTPStatus.UNAUTHORIZED, "unauthorized")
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
    parser = argparse.ArgumentParser(description="Loopback-only private M4A idea ingest")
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