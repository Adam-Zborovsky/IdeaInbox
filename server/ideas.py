#!/usr/bin/env python3
"""Read-only Idea Inbox lifecycle viewer.

The primary Idea Inbox database is always opened read-only. Decisions are merely
proposals saved in a private atomic sidecar; this program never changes captures,
transcripts, cards, memory, or external systems.
"""
import argparse
import fcntl
import json
import os
import sqlite3
import sys
import tempfile
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

DECISIONS = ("investigate", "develop", "later", "dismiss", "research", "discuss")
ACTIVE_STATES = ("open", "revisit")
SIDE_CAR_SUFFIX = ".ideas-proposals.json"


def connect_readonly(database: Path) -> sqlite3.Connection:
    """Open an existing primary database without any write capability."""
    path = database.expanduser().resolve(strict=True)
    connection = sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)
    connection.row_factory = sqlite3.Row
    return connection


def stage(transcript_status: str | None, batched: bool, cards: list[dict[str, Any]]) -> str:
    if cards:
        return "interpreted"
    if batched:
        return "ignored"
    if transcript_status == "ready":
        return "transcribed"
    if transcript_status in ("needs_review", "failed"):
        return transcript_status
    return "received"


def _schema_has(connection: sqlite3.Connection, table: str) -> bool:
    return bool(connection.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)
    ).fetchone())


def captures(database: Path, limit: int | None = None) -> list[dict[str, Any]]:
    """Return captures newest first, cards grouped under their originating capture."""
    with connect_readonly(database) as connection:
        if not _schema_has(connection, "captures"):
            return []
        transcript_join = "LEFT JOIN transcripts t ON t.id=c.id" if _schema_has(connection, "transcripts") else ""
        transcript_fields = "t.text, t.status, t.language, t.transcribed_at" if transcript_join else "NULL, NULL, NULL, NULL"
        batch_field = "EXISTS(SELECT 1 FROM idea_batches b WHERE b.capture=c.id)" if _schema_has(connection, "idea_batches") else "0"
        sql = f"""
            SELECT c.id, c.source, c.captured_at, c.received_at,
                   {transcript_fields}, {batch_field} AS batched
              FROM captures c {transcript_join}
             ORDER BY c.captured_at DESC, c.id DESC
        """
        if limit is not None:
            sql += " LIMIT ?"
            rows = connection.execute(sql, (limit,)).fetchall()
        else:
            rows = connection.execute(sql).fetchall()
        result = [dict(row) for row in rows]
        if not result:
            return []
        cards_by_capture: dict[str, list[dict[str, Any]]] = defaultdict(list)
        if _schema_has(connection, "ideas"):
            ids = [item["id"] for item in result]
            marks = ",".join("?" for _ in ids)
            card_rows = connection.execute(
                f"""SELECT id, capture, quote, title, mode, question, finding, plan, state, shared
                      FROM ideas WHERE capture IN ({marks}) ORDER BY rowid""", ids
            ).fetchall()
            for row in card_rows:
                card = dict(row)
                card["shared"] = bool(card["shared"])
                cards_by_capture[card["capture"]].append(card)
        for item in result:
            item["cards"] = cards_by_capture[item["id"]]
            item["stage"] = stage(item.pop("status"), bool(item.pop("batched")), item["cards"])
            text = item.pop("text")
            language = item.pop("language")
            transcribed_at = item.pop("transcribed_at")
            item["transcript"] = None if text is None and language is None and transcribed_at is None else {
                "text": text or "", "language": language, "transcribed_at": transcribed_at,
            }
        return result


def all_cards(database: Path) -> list[dict[str, Any]]:
    return [card | {"capture_stage": capture["stage"], "captured_at": capture["captured_at"]}
            for capture in captures(database)
            for card in capture["cards"]]


def select_view(database: Path, command: str, limit: int) -> list[dict[str, Any]]:
    items = captures(database, limit if command == "latest" else None)
    if command == "latest":
        return items
    if command == "pending":
        return [item for item in items if item["stage"] in ("received", "transcribed", "needs_review", "failed")]
    cards = all_cards(database)
    if command == "questions":
        return [card for card in cards if card["state"] in ACTIVE_STATES and card["question"].strip()]
    if command == "research":
        return [card for card in cards if card["state"] in ACTIVE_STATES and card["mode"] == "research"]
    if command == "archive":
        return [card for card in cards if card["state"] == "archived"]
    if command == "open":
        grouped: list[dict[str, Any]] = []
        for capture in items:
            active_cards = [card for card in capture["cards"] if card["state"] in ACTIVE_STATES]
            if active_cards:
                grouped.append(capture | {"cards": active_cards})
        return grouped
    raise ValueError(f"unknown view: {command}")


def show(database: Path, identifier: str) -> dict[str, Any]:
    matches: list[dict[str, Any]] = []
    for capture in captures(database):
        if capture["id"] == identifier:
            return capture
        if capture["id"].startswith(identifier):
            matches.append(capture)
        for card in capture["cards"]:
            if card["id"] == identifier:
                result = dict(card)
                result["capture"] = {key: capture[key] for key in ("id", "source", "captured_at", "received_at", "stage", "transcript")}
                return result
            if card["id"].startswith(identifier):
                matches.append(card)
    if len(matches) == 1:
        return show(database, matches[0]["id"])
    if len(matches) > 1:
        raise ValueError("ambiguous ID; use a longer stable ID")
    raise ValueError("unknown ID")


def sidecar_path(database: Path) -> Path:
    return database.expanduser().resolve(strict=True).with_name(database.name + SIDE_CAR_SUFFIX)


def _read_proposals(path: Path) -> list[dict[str, Any]]:
    if not path.exists():
        return []
    try:
        document = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError(f"invalid proposal sidecar: {exc}") from exc
    if not isinstance(document, dict) or not isinstance(document.get("proposals"), list):
        raise ValueError("invalid proposal sidecar")
    return document["proposals"]


def write_proposal(database: Path, identifier: str, decision: str, note: str = "", memory_candidate: str = "") -> Path:
    """Record an explicitly requested proposal without modifying the primary DB."""
    if decision not in DECISIONS:
        raise ValueError("decision must be one of: " + ", ".join(DECISIONS))
    if len(note) > 2000 or len(memory_candidate) > 2000:
        raise ValueError("note and memory candidate must be at most 2000 characters")
    item = show(database, identifier)  # validates a stable existing card/capture ID
    target_id = item.get("id", identifier)
    path = sidecar_path(database)
    with path.with_suffix('.lock').open('a') as guard:
        fcntl.flock(guard, fcntl.LOCK_EX)
        return _store(path, target_id, decision, note, memory_candidate)


def _store(path, target_id, decision, note, memory_candidate):
    proposals = _read_proposals(path)
    proposal = {
        "id": target_id,
        "decision": decision,
        "note": note,
        "memory_candidate": memory_candidate or None,
        "created_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "status": "proposed",
        "executed": False,
    }
    document = {"version": 1, "proposals": proposals + [proposal]}
    fd, temporary = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=path.parent)
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(document, handle, ensure_ascii=False, indent=2)
            handle.write("\n")
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, path)
        os.chmod(path, 0o600)
    except BaseException:
        try:
            os.unlink(temporary)
        except FileNotFoundError:
            pass
        raise
    return path


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path, help="existing Idea Inbox SQLite database")
    parser.add_argument("command", nargs="?", choices=("open", "latest", "pending", "questions", "research", "archive", "show", "decide", "decisions"), default="open")
    parser.add_argument("id", nargs="?", help="full stable ID (a unique prefix is accepted for show/decide)")
    parser.add_argument("--limit", type=int, default=20)
    parser.add_argument("--decision", choices=DECISIONS)
    parser.add_argument("--note", default="")
    parser.add_argument("--memory-candidate", default="", help="proposal only; never stores memory")
    args = parser.parse_args(argv)
    if args.limit < 1 or args.limit > 500:
        parser.error("--limit must be between 1 and 500")
    try:
        if args.command == "decisions":
            output = _read_proposals(sidecar_path(args.database))[-args.limit:][::-1]
        elif args.command == "show":
            if not args.id:
                parser.error("show requires ID")
            output: Any = show(args.database, args.id)
        elif args.command == "decide":
            if not args.id or not args.decision:
                parser.error("decide requires ID and --decision")
            output = {"proposal_sidecar": str(write_proposal(args.database, args.id, args.decision, args.note, args.memory_candidate)), "executed": False}
        else:
            output = select_view(args.database, args.command, args.limit)
        print(json.dumps(output, ensure_ascii=False, indent=2))
        return 0
    except (OSError, sqlite3.Error, ValueError) as exc:
        print(f"ideas: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
