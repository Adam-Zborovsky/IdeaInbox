import hashlib
import importlib.util
import json
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

MODULE_PATH = Path(__file__).with_name("ideas.py")
spec = importlib.util.spec_from_file_location("ideas", MODULE_PATH)
ideas = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = ideas
spec.loader.exec_module(ideas)

OPEN_ID = "a" * 32
ARCHIVED_ID = "b" * 32


class IdeasTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.db = Path(self.temp.name) / "inbox.sqlite3"
        conn = sqlite3.connect(self.db)
        conn.executescript("""
            CREATE TABLE captures (id TEXT PRIMARY KEY, audio BLOB, source TEXT,
                captured_at TEXT, received_at TEXT, sha256 TEXT);
            CREATE TABLE transcripts (id TEXT PRIMARY KEY, text TEXT, status TEXT,
                language TEXT, transcribed_at TEXT);
            CREATE TABLE idea_batches (capture TEXT PRIMARY KEY);
            CREATE TABLE ideas (id TEXT PRIMARY KEY, capture TEXT, quote TEXT, title TEXT,
                mode TEXT, question TEXT, finding TEXT, plan TEXT, state TEXT, shared INTEGER);
        """)
        rows = [
            ("capture-open", b"x", "watch", "2026-01-05T00:00:00Z", "2026-01-05T00:00:01Z", "x"),
            ("capture-ready", b"x", "phone", "2026-01-04T00:00:00Z", "2026-01-04T00:00:01Z", "x"),
            ("capture-ignored", b"x", "watch", "2026-01-03T00:00:00Z", "2026-01-03T00:00:01Z", "x"),
            ("capture-failed", b"x", "watch", "2026-01-02T00:00:00Z", "2026-01-02T00:00:01Z", "x"),
            ("capture-archive", b"x", "phone", "2026-01-01T00:00:00Z", "2026-01-01T00:00:01Z", "x"),
        ]
        conn.executemany("INSERT INTO captures VALUES (?, ?, ?, ?, ?, ?)", rows)
        conn.executemany("INSERT INTO transcripts VALUES (?, ?, ?, ?, ?)", [
            ("capture-open", "Build a small private inbox", "ready", "en", "2026-01-05T00:01:00Z"),
            ("capture-ready", "Consider this", "ready", "en", "2026-01-04T00:01:00Z"),
            ("capture-ignored", "Oops", "ready", "en", "2026-01-03T00:01:00Z"),
            ("capture-failed", "", "failed", None, "2026-01-02T00:01:00Z"),
            ("capture-archive", "Research alternatives", "ready", "en", "2026-01-01T00:01:00Z"),
        ])
        conn.execute("INSERT INTO idea_batches VALUES (?)", ("capture-open",))
        conn.execute("INSERT INTO idea_batches VALUES (?)", ("capture-ignored",))
        conn.executemany("INSERT INTO ideas VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", [
            (OPEN_ID, "capture-open", "Build", "Private inbox", "investigate", "Which storage?", "", "", "open", 0),
            (ARCHIVED_ID, "capture-archive", "Research", "Alternatives", "research", "", "Compare", "Plan", "archived", 0),
        ])
        conn.commit()
        conn.close()

    def tearDown(self):
        self.temp.cleanup()

    def digest(self):
        return hashlib.sha256(self.db.read_bytes()).hexdigest()

    def test_stages_and_default_open_are_grouped_by_capture(self):
        records = ideas.captures(self.db)
        self.assertEqual([record["stage"] for record in records], [
            "interpreted", "transcribed", "ignored", "failed", "interpreted",
        ])
        opened = ideas.select_view(self.db, "open", 20)
        self.assertEqual(len(opened), 1)
        self.assertEqual(opened[0]["id"], "capture-open")
        self.assertEqual(opened[0]["cards"][0]["id"], OPEN_ID)
        self.assertEqual(opened[0]["transcript"]["text"], "Build a small private inbox")

    def test_lifecycle_filters_and_show_include_stable_ids_and_transcript(self):
        self.assertEqual([row["id"] for row in ideas.select_view(self.db, "pending", 20)],
                         ["capture-ready", "capture-failed"])
        self.assertEqual([row["id"] for row in ideas.select_view(self.db, "questions", 20)], [OPEN_ID])
        self.assertEqual(ideas.select_view(self.db, "research", 20), [])
        self.assertEqual([row["id"] for row in ideas.select_view(self.db, "archive", 20)], [ARCHIVED_ID])
        shown = ideas.show(self.db, OPEN_ID[:12])
        self.assertEqual(shown["id"], OPEN_ID)
        self.assertEqual(shown["capture"]["transcript"]["text"], "Build a small private inbox")

    def test_decision_is_a_private_atomic_proposal_and_never_writes_primary(self):
        before = self.digest()
        proposal_path = ideas.write_proposal(self.db, OPEN_ID, "develop", "after review", "Could remember storage preference")
        self.assertEqual(before, self.digest())
        self.assertEqual(proposal_path.stat().st_mode & 0o777, 0o600)
        proposal = json.loads(proposal_path.read_text())["proposals"][0]
        self.assertEqual(proposal["decision"], "develop")
        self.assertEqual(proposal["memory_candidate"], "Could remember storage preference")
        self.assertEqual(proposal["status"], "proposed")
        self.assertFalse(proposal.get("executed", True))

    def test_cli_default_and_decide_do_not_execute_untrusted_input(self):
        before = self.digest()
        command = [sys.executable, str(MODULE_PATH), str(self.db)]
        output = subprocess.run(command, check=True, text=True, capture_output=True)
        self.assertEqual(json.loads(output.stdout)[0]["cards"][0]["id"], OPEN_ID)
        decision = subprocess.run(command + ["decide", OPEN_ID, "--decision", "discuss", "--note", "$(whoami)"],
                                  check=True, text=True, capture_output=True)
        self.assertFalse(json.loads(decision.stdout)["executed"])
        self.assertEqual(before, self.digest())


if __name__ == "__main__":
    unittest.main()
