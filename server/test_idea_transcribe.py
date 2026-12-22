#!/usr/bin/env python3
import importlib.util
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

MODULE_PATH = Path(__file__).with_name("idea_transcribe.py")
spec = importlib.util.spec_from_file_location("idea_transcribe", MODULE_PATH)
idea = importlib.util.module_from_spec(spec)
assert spec and spec.loader
sys.modules[spec.name] = idea
spec.loader.exec_module(idea)


class FakeModel:
    def __init__(self, text="private note", language="en", probability=0.99):
        self.text, self.language, self.probability = text, language, probability
        self.calls = 0

    def transcribe(self, _path, **_kwargs):
        self.calls += 1
        return [SimpleNamespace(text=self.text)], SimpleNamespace(
            language=self.language, language_probability=self.probability)


def make_db(path: str) -> None:
    conn = sqlite3.connect(path)
    conn.execute("""CREATE TABLE captures (
        id TEXT PRIMARY KEY, audio BLOB, source TEXT, captured_at TEXT,
        received_at TEXT, sha256 TEXT)""")
    conn.execute("INSERT INTO captures VALUES (?, ?, ?, ?, ?, ?)",
                 ("cap-1", b"not-real-audio", "test", "2026-01-01T00:00:00Z", None, "x"))
    conn.commit()
    conn.close()


def fake_decode(_audio: bytes, directory: str) -> str:
    path = Path(directory) / "decoded.wav"
    path.write_bytes(b"wav")
    return str(path)


class IdeaTranscribeTests(unittest.TestCase):
    def test_success_writes_separate_result_and_keeps_capture_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            db = str(Path(tmp) / "ideas.sqlite")
            make_db(db)
            with patch.object(idea, "decode_to_wav", fake_decode):
                counts = idea.run(db, model=FakeModel("  keep this private  "))
            self.assertEqual(counts, {"ready": 1})
            conn = sqlite3.connect(db)
            self.assertEqual(conn.execute("SELECT audio FROM captures WHERE id='cap-1'").fetchone()[0],
                             b"not-real-audio")
            self.assertEqual(conn.execute("SELECT text, status, language FROM transcripts").fetchone(),
                             ("keep this private", "ready", "en"))
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM captures").fetchone()[0], 1)
            conn.close()

    def test_silence_and_low_language_confidence_need_review(self):
        with tempfile.TemporaryDirectory() as tmp:
            db = str(Path(tmp) / "ideas.sqlite")
            make_db(db)
            with patch.object(idea, "decode_to_wav", fake_decode):
                idea.run(db, model=FakeModel("", "en"))
            conn = sqlite3.connect(db)
            self.assertEqual(conn.execute("SELECT text, status FROM transcripts").fetchone(),
                             ("", "needs_review"))
            conn.close()
            # A fresh database demonstrates the ambiguity branch separately.
            second = str(Path(tmp) / "ambiguous.sqlite")
            make_db(second)
            with patch.object(idea, "decode_to_wav", fake_decode):
                idea.run(second, model=FakeModel("possibly words", "en", 0.1))
            conn = sqlite3.connect(second)
            self.assertEqual(conn.execute("SELECT status FROM transcripts").fetchone()[0], "needs_review")
            conn.close()

    def test_bounded_retry_records_failed_without_audio_or_exception_text(self):
        with tempfile.TemporaryDirectory() as tmp:
            db = str(Path(tmp) / "ideas.sqlite")
            make_db(db)
            failures = []
            def failing_decode(_audio, _directory):
                failures.append(1)
                raise RuntimeError("audio bytes must not leak")
            with patch.object(idea, "decode_to_wav", failing_decode):
                counts = idea.run(db, model=FakeModel())
            self.assertEqual(counts, {"failed": 1})
            self.assertEqual(len(failures), idea.MAX_ATTEMPTS)
            conn = sqlite3.connect(db)
            self.assertEqual(conn.execute("SELECT text, status, attempts, error_kind FROM transcripts").fetchone(),
                             ("", "failed", idea.MAX_ATTEMPTS, "RuntimeError"))
            conn.close()

    def test_decode_hides_ffmpeg_diagnostics(self):
        with tempfile.TemporaryDirectory() as tmp:
            with patch.object(idea.subprocess, "run", return_value=subprocess.CompletedProcess([], 1)) as run:
                with self.assertRaises(RuntimeError):
                    idea.decode_to_wav(b"sensitive-audio", tmp)
            kwargs = run.call_args.kwargs
            self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
            self.assertEqual(kwargs["stdout"], subprocess.DEVNULL)


if __name__ == "__main__":
    unittest.main()