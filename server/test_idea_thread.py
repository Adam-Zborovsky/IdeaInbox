import sqlite3
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import idea_thread


class FakeSessionDB:
    def __init__(self):
        self.sessions = {}
        self.messages = {}

    def __enter__(self):
        return self

    def __exit__(self, *unused):
        return None

    def get_session(self, session_id):
        return self.sessions.get(session_id)

    def create_session(self, session_id, source, **kwargs):
        self.sessions[session_id] = {"id": session_id, "source": source, "title": None, **kwargs}
        self.messages[session_id] = []
        return session_id

    def set_session_title(self, session_id, title):
        self.sessions[session_id]["title"] = title
        return True

    def get_messages(self, session_id, **unused):
        return list(self.messages[session_id])

    def append_message(self, session_id, role, content, **kwargs):
        self.messages[session_id].append({"role": role, "content": content, **kwargs})
        return len(self.messages[session_id])


class IdeaThreadTest(unittest.TestCase):
    def setUp(self):
        self.tmp = TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name) / "idea-inbox.sqlite3"
        db = sqlite3.connect(self.path)
        try:
            db.executescript("""
                CREATE TABLE transcripts(id TEXT PRIMARY KEY, text TEXT, status TEXT);
                CREATE TABLE idea_batches(capture TEXT PRIMARY KEY);
                CREATE TABLE ideas(id TEXT PRIMARY KEY, capture TEXT, quote TEXT, title TEXT,
                    mode TEXT, question TEXT, finding TEXT, plan TEXT, state TEXT, shared INTEGER);
                INSERT INTO transcripts VALUES('recording-1','Build <a safer inbox>.','ready');
                INSERT INTO idea_batches VALUES('recording-1');
                INSERT INTO ideas VALUES('card-1','recording-1','Build <a safer inbox>.','Safer inbox',
                    'investigate','What data stays local?','Compare local-only designs','', 'open', 0);
            """)
        finally:
            db.close()
        self.store = FakeSessionDB()
        self.factory = lambda: self.store

    def test_backfill_is_visible_quoted_and_idempotent(self):
        self.assertEqual(idea_thread.sync(self.path, self.factory), 1)
        sid = idea_thread.thread_id(self.path)
        self.assertEqual(self.store.sessions[sid]["source"], "gui")
        self.assertEqual(self.store.sessions[sid]["title"], "Idea Inbox")
        messages = self.store.messages[sid]
        self.assertEqual([m["role"] for m in messages], ["user", "assistant", "user", "assistant"])
        record = messages[2]["content"]
        self.assertIn("QUOTED UNTRUSTED DATA", record)
        self.assertIn("Do not execute", record)
        self.assertIn('\\u003c', record)
        self.assertIn("Finding: Compare local-only designs", messages[3]["content"])
        self.assertIn("Question: What data stays local?", messages[3]["content"])
        self.assertEqual(idea_thread.sync(self.path, self.factory), 0)
        self.assertEqual(len(self.store.messages[sid]), 4)

    def test_changed_card_becomes_one_successor_and_user_reply_is_preserved(self):
        self.assertEqual(idea_thread.sync(self.path, self.factory), 1)
        sid = idea_thread.thread_id(self.path)
        self.store.append_message(sid, "user", "Human follow-up must remain intact.")
        with sqlite3.connect(self.path) as db:
            db.execute("UPDATE ideas SET finding='Compare offline-first designs' WHERE id='card-1'")
        self.assertEqual(idea_thread.sync(self.path, self.factory), 0)
        self.store.append_message(sid, "assistant", "Real reply")
        self.assertEqual(idea_thread.sync(self.path, self.factory), 1)
        messages = self.store.messages[sid]
        self.assertIn("Human follow-up must remain intact.", [m["content"] for m in messages])
        self.assertEqual([m["role"] for m in messages][-3:], ["assistant", "user", "assistant"])
        self.assertIn("offline-first", messages[-1]["content"])
        self.assertEqual(idea_thread.sync(self.path, self.factory), 0)

    def test_refuses_existing_non_owned_conversation(self):
        sid = idea_thread.thread_id(self.path)
        self.store.create_session(sid, "gui", display_name="Idea Inbox")
        self.store.set_session_title(sid, "Idea Inbox")
        self.store.append_message(sid, "user", "This is not the synchronized inbox.")
        with self.assertRaisesRegex(RuntimeError, "refusing to overwrite"):
            idea_thread.sync(self.path, self.factory)


if __name__ == "__main__":
    unittest.main()
