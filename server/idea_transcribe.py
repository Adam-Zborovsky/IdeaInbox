#!/usr/bin/env python3
"""Privately transcribe captured voice ideas with local faster-whisper.

The `captures` table is treated as immutable.  This program writes only the
separate `transcripts` table and emits aggregate counts, never audio or text.
"""
from __future__ import annotations

import argparse
import logging
import os
import sqlite3
import subprocess
import sys
import tempfile
import time
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Iterable

MODEL_NAME = "base"
MAX_ATTEMPTS = 3
RETRY_DELAY_SECONDS = 0.35
AMBIGUOUS_LANGUAGE_PROBABILITY = 0.50
LOG = logging.getLogger("idea_transcribe")


@dataclass(frozen=True)
class Result:
    text: str
    status: str
    language: str | None


def configure_db(conn: sqlite3.Connection) -> None:
    """Create output storage without changing the source captures schema."""
    conn.execute(
        """CREATE TABLE IF NOT EXISTS transcripts (
            id TEXT PRIMARY KEY,
            text TEXT,
            status TEXT NOT NULL,
            language TEXT,
            attempts INTEGER NOT NULL DEFAULT 0,
            error_kind TEXT,
            transcribed_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
            CHECK (status IN ('ready', 'needs_review', 'failed'))
        )"""
    )
    # Compatible with an early version containing just the required columns.
    columns = {row[1] for row in conn.execute("PRAGMA table_info(transcripts)")}
    for name, definition in (
        ("attempts", "INTEGER NOT NULL DEFAULT 0"),
        ("error_kind", "TEXT"),
        ("transcribed_at", "TEXT"),
    ):
        if name not in columns:
            conn.execute(f"ALTER TABLE transcripts ADD COLUMN {name} {definition}")
    conn.commit()


def pending_captures(conn: sqlite3.Connection, capture_id: str | None, limit: int,
                     retry_failed: bool) -> Iterable[tuple[str, bytes]]:
    where = "c.id = ?" if capture_id else "1=1"
    params: list[object] = [capture_id] if capture_id else []
    # A completed review state is durable; only unprocessed rows (or explicitly
    # requested failed rows) are candidates.  This avoids repeating work forever.
    where += " AND (t.id IS NULL"
    if retry_failed:
        where += " OR t.status = 'failed'"
    where += ")"
    params.append(limit)
    return conn.execute(
        f"""SELECT c.id, c.audio FROM captures AS c
              LEFT JOIN transcripts AS t ON t.id = c.id
              WHERE {where}
              ORDER BY c.captured_at, c.id LIMIT ?""",
        params,
    )


def decode_to_wav(audio: bytes, directory: str) -> str:
    """Decode in a 0700 directory. ffmpeg diagnostics are deliberately hidden."""
    fd, wav_path = tempfile.mkstemp(suffix=".wav", dir=directory)
    os.close(fd)
    os.chmod(wav_path, 0o600)
    try:
        # Android M4A metadata can follow audio; ffmpeg needs seekable input.
        with tempfile.NamedTemporaryFile(dir=directory, suffix='.m4a') as source:
            source.write(audio)
            source.flush()
            completed = subprocess.run(
                ['ffmpeg', '-nostdin', '-hide_banner', '-loglevel', 'error',
                 '-protocol_whitelist', 'file', '-f', 'mov', '-i', source.name,
                 '-t', '305', '-vn', '-ac', '1', '-ar', '16000', '-f', 'wav', '-y', wav_path],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                check=False, timeout=45,
            )
        if completed.returncode != 0 or os.path.getsize(wav_path) < 45:
            raise RuntimeError("AudioDecodeError")
        return wav_path
    except BaseException:
        Path(wav_path).unlink(missing_ok=True)
        raise


def transcribe_once(model: object, wav_path: str) -> Result:
    segments, info = model.transcribe(wav_path, beam_size=5, vad_filter=True)
    text = " ".join(segment.text.strip() for segment in segments if segment.text.strip()).strip()
    language = getattr(info, "language", None)
    probability = getattr(info, "language_probability", None)
    if not text:
        return Result("", "needs_review", language)
    if not language or (probability is not None and probability < AMBIGUOUS_LANGUAGE_PROBABILITY):
        return Result(text, "needs_review", language)
    return Result(text, "ready", language)


def transcribe_with_retry(model: object, audio: bytes, attempts: int = MAX_ATTEMPTS,
                          sleeper: Callable[[float], None] = time.sleep) -> tuple[Result, int, str | None]:
    """Retry transient decode/model faults a finite number of times."""
    last_kind: str | None = None
    with tempfile.TemporaryDirectory(prefix="idea-transcribe-") as temp_dir:
        os.chmod(temp_dir, 0o700)
        for number in range(1, attempts + 1):
            wav_path: str | None = None
            try:
                wav_path = decode_to_wav(audio, temp_dir)
                return transcribe_once(model, wav_path), number, None
            except (OSError, RuntimeError, subprocess.SubprocessError) as exc:
                last_kind = type(exc).__name__
                if number < attempts:
                    sleeper(RETRY_DELAY_SECONDS * number)
            finally:
                if wav_path:
                    Path(wav_path).unlink(missing_ok=True)
    return Result("", "failed", None), attempts, last_kind or "TranscriptionError"


def save_result(conn: sqlite3.Connection, capture_id: str, result: Result,
                attempts: int, error_kind: str | None) -> None:
    conn.execute(
        """INSERT INTO transcripts (id, text, status, language, attempts, error_kind, transcribed_at)
           VALUES (?, ?, ?, ?, ?, ?, strftime('%Y-%m-%dT%H:%M:%fZ','now'))
           ON CONFLICT(id) DO UPDATE SET text=excluded.text, status=excluded.status,
             language=excluded.language, attempts=excluded.attempts, error_kind=excluded.error_kind,
             transcribed_at=excluded.transcribed_at""",
        (capture_id, result.text, result.status, result.language, attempts, error_kind),
    )
    conn.commit()


def load_model() -> object:
    from faster_whisper import WhisperModel
    # local_files_only prevents an idea-capture job from downloading or uploading anything.
    return WhisperModel(MODEL_NAME, device="cpu", compute_type="int8", local_files_only=True)


def run(db_path: str, capture_id: str | None = None, limit: int = 25,
        retry_failed: bool = False, model: object | None = None) -> Counter[str]:
    if limit < 1:
        raise ValueError("limit must be at least 1")
    conn = sqlite3.connect(db_path, timeout=30)
    try:
        configure_db(conn)
        active_model = model
        counts: Counter[str] = Counter()
        for current_id, audio in pending_captures(conn, capture_id, limit, retry_failed):
            if active_model is None:
                active_model = load_model()
            if not isinstance(audio, bytes) or not audio:
                result, used, error = Result("", "failed", None), 0, "MissingAudio"
            else:
                result, used, error = transcribe_with_retry(active_model, audio)
            save_result(conn, current_id, result, used, error)
            counts[result.status] += 1
        return counts
    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Offline private voice-idea transcription")
    parser.add_argument("db", help="SQLite database containing captures")
    parser.add_argument("--id", dest="capture_id", help="process one capture ID")
    parser.add_argument("--limit", type=int, default=25, help="maximum captures (default: 25)")
    parser.add_argument("--retry-failed", action="store_true", help="retry previously failed captures")
    args = parser.parse_args(argv)
    try:
        counts = run(args.db, args.capture_id, args.limit, args.retry_failed)
    except Exception as exc:
        # Do not expose values from the database, ffmpeg, or model errors.
        LOG.error("transcription run failed: %s", type(exc).__name__)
        return 1
    print("processed " + " ".join(f"{status}={counts[status]}" for status in
                                   ("ready", "needs_review", "failed")))
    return 0


if __name__ == "__main__":
    # Keep the command's observable output free of decoded content and model detail.
    logging.basicConfig(level=logging.WARNING, format="%(levelname)s %(message)s")
    raise SystemExit(main())