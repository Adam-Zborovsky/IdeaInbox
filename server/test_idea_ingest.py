#!/usr/bin/env python3
"""Integration tests for the loopback private idea ingest endpoint."""
from __future__ import annotations

import http.client
import importlib.util
import json
import sqlite3
import subprocess
import sys
import tempfile
import threading
import unittest
from datetime import datetime, timezone
from pathlib import Path

MODULE_PATH = Path(__file__).with_name("idea_ingest.py")
spec = importlib.util.spec_from_file_location("idea_ingest", MODULE_PATH)
assert spec and spec.loader
idea_ingest = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = idea_ingest
spec.loader.exec_module(idea_ingest)

TOKEN = "test-private-token"
CAPTURE_ID = "8d4f7e68-6e49-4bc9-a0a9-6512a4f9e155"
OTHER_ID = "9a196bc3-89e3-4c0f-a182-679e79cc0d2b"


class IdeaIngestIntegrationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.temp_dir = tempfile.TemporaryDirectory()
        cls.db_path = str(Path(cls.temp_dir.name) / "private-captures.sqlite3")
        cls.server = idea_ingest.make_server(cls.db_path, TOKEN)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.port = cls.server.server_port
        cls.audio_one = cls._make_m4a("440")
        cls.audio_two = cls._make_m4a("880")

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=5)
        cls.temp_dir.cleanup()

    @classmethod
    def _make_m4a(cls, frequency: str) -> bytes:
        output = Path(cls.temp_dir.name) / f"tone-{frequency}.m4a"
        subprocess.run(
            [
                "ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                f"sine=frequency={frequency}:sample_rate=44100:duration=0.2",
                "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", "-y", str(output),
            ],
            check=True,
            timeout=20,
        )
        return output.read_bytes()

    def request(self, identifier: str, body: bytes = b"", **headers: str) -> tuple[int, dict[str, str]]:
        all_headers = {
            "Authorization": f"Bearer {TOKEN}",
            "Content-Type": "audio/mp4",
            "X-Idea-Source": "watch",
            "X-Captured-At": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        }
        all_headers.update(headers)
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        connection.request("PUT", f"/v1/ideas/{identifier}", body=body, headers=all_headers)
        response = connection.getresponse()
        payload = json.loads(response.read())
        status = response.status
        connection.close()
        return status, payload

    @staticmethod
    def database_row(query: str, parameters: tuple[str, ...]) -> tuple | None:
        conn = sqlite3.connect(IdeaIngestIntegrationTests.db_path)
        try:
            return conn.execute(query, parameters).fetchone()
        finally:
            conn.close()

    def test_loopback_server_and_durable_insert(self) -> None:
        self.assertEqual(self.server.server_address[0], "127.0.0.1")
        status, payload = self.request(CAPTURE_ID, self.audio_one)
        self.assertEqual(status, 201)
        self.assertEqual(payload, {"id": CAPTURE_ID, "status": "received"})
        row = self.database_row(
            "SELECT id, audio, source, captured_at, received_at, sha256 FROM captures WHERE id = ?", (CAPTURE_ID,)
        )
        self.assertEqual(row[0], CAPTURE_ID)
        self.assertEqual(row[1], self.audio_one)
        self.assertEqual(row[2], "watch")
        self.assertTrue(row[3].endswith("Z"))
        self.assertTrue(row[4].endswith("Z"))
        self.assertEqual(len(row[5]), 64)

    def test_same_bytes_is_idempotent_but_different_bytes_conflict(self) -> None:
        status, payload = self.request(CAPTURE_ID, self.audio_one, **{"X-Idea-Source": "phone"})
        self.assertEqual((status, payload), (200, {"id": CAPTURE_ID, "status": "received"}))
        status, payload = self.request(CAPTURE_ID, self.audio_two)
        self.assertEqual(status, 409)
        self.assertIn("different audio", payload["error"])

    def test_authentication_failures_do_not_store_audio(self) -> None:
        for header_value in ("", "Bearer wrong-token", "Basic ignored"):
            status, payload = self.request(OTHER_ID, self.audio_one, Authorization=header_value)
            self.assertEqual(status, 401)
            self.assertEqual(payload, {"error": "unauthorized"})
        self.assertIsNone(self.database_row("SELECT id FROM captures WHERE id = ?", (OTHER_ID,)))

    def test_request_contract_rejections(self) -> None:
        cases = [
            ("8D4F7E68-6E49-4BC9-A0A9-6512A4F9E155", self.audio_one, {}, 400),
            (OTHER_ID, self.audio_one, {"Content-Type": "audio/aac"}, 415),
            (OTHER_ID, self.audio_one, {"X-Idea-Source": "laptop"}, 400),
            (OTHER_ID, self.audio_one, {"X-Captured-At": "2026-01-01T00:00:00+00:00"}, 400),
            (OTHER_ID, b"not an m4a", {}, 415),
        ]
        for identifier, body, headers, expected in cases:
            with self.subTest(expected=expected, headers=headers):
                status, _payload = self.request(identifier, body, **headers)
                self.assertEqual(status, expected)

    def test_declared_body_larger_than_ten_mebibytes_is_rejected(self) -> None:
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        connection.putrequest("PUT", f"/v1/ideas/{OTHER_ID}")
        connection.putheader("Authorization", f"Bearer {TOKEN}")
        connection.putheader("Content-Type", "audio/mp4")
        connection.putheader("X-Idea-Source", "watch")
        connection.putheader("X-Captured-At", "2026-01-01T00:00:00Z")
        connection.putheader("Content-Length", str(idea_ingest.MAX_AUDIO_BYTES + 1))
        connection.endheaders()
        response = connection.getresponse()
        self.assertEqual(response.status, 413)
        self.assertEqual(json.loads(response.read()), {"error": "Content-Length must be 1 through 10 MiB"})
        connection.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)