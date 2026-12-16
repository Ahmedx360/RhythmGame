"""Persistent local match history for the Windows room host."""
from __future__ import annotations

import json
import os
import sqlite3
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


def default_database_path() -> Path:
    root = Path(os.environ.get("APPDATA", Path.home())) / "RhythmGame"
    root.mkdir(parents=True, exist_ok=True)
    return root / "multiplayer_history.sqlite3"


class HistoryStore:
    def __init__(self, path: str | Path | None = None) -> None:
        self.path = Path(path) if path else default_database_path()
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with closing(self._connect()) as db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS matches (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    played_at TEXT NOT NULL,
                    room_code TEXT NOT NULL,
                    song_title TEXT NOT NULL,
                    difficulty TEXT NOT NULL,
                    round_id TEXT NOT NULL,
                    results_json TEXT NOT NULL
                )
            """)
            db.commit()

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self.path, timeout=10)
        db.row_factory = sqlite3.Row
        return db

    def record_match(
        self, room_code: str, song_title: str, difficulty: str,
        round_id: str, results: list[dict[str, Any]]
    ) -> int:
        with closing(self._connect()) as db:
            cursor = db.execute(
                """INSERT INTO matches
                   (played_at, room_code, song_title, difficulty, round_id, results_json)
                   VALUES (?, ?, ?, ?, ?, ?)""",
                (
                    datetime.now(timezone.utc).isoformat(timespec="seconds"),
                    room_code, song_title, difficulty, round_id,
                    json.dumps(results, ensure_ascii=False, separators=(",", ":")),
                ),
            )
            db.commit()
            return int(cursor.lastrowid)

    def recent_matches(self, limit: int = 100) -> list[dict[str, Any]]:
        with closing(self._connect()) as db:
            rows = db.execute(
                "SELECT * FROM matches ORDER BY id DESC LIMIT ?", (max(1, min(limit, 500)),)
            ).fetchall()
        return [{
            "id": row["id"], "played_at": row["played_at"],
            "room_code": row["room_code"], "song_title": row["song_title"],
            "difficulty": row["difficulty"], "round_id": row["round_id"],
            "results": json.loads(row["results_json"]),
        } for row in rows]
