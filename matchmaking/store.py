"""PostgreSQL persistence for Render-hosted RhythmGame multiplayer."""
from __future__ import annotations

import hashlib
import secrets
import uuid
from datetime import datetime, timezone
from typing import Any

from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from psycopg_pool import ConnectionPool


class StoreError(Exception):
    def __init__(self, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.status_code = status_code


class MultiplayerStore:
    """Database is authoritative; WebSocket objects remain in the API process."""

    def __init__(self, database_url: str) -> None:
        self.pool = ConnectionPool(
            conninfo=database_url,
            min_size=1,
            max_size=8,
            kwargs={"row_factory": dict_row},
            open=False,
            name="rhythmgame-multiplayer",
        )

    def open(self) -> None:
        self.pool.open()
        self.pool.wait(timeout=30)
        self.initialize()

    def close(self) -> None:
        self.pool.close()

    def ping(self) -> bool:
        with self.pool.connection() as conn:
            row = conn.execute("SELECT 1 AS ok").fetchone()
            return bool(row and row["ok"] == 1)

    def initialize(self) -> None:
        statements = [
            """
            CREATE TABLE IF NOT EXISTS players (
                player_id UUID PRIMARY KEY,
                display_name TEXT NOT NULL,
                created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS rooms (
                room_code VARCHAR(6) PRIMARY KEY,
                host_player_id UUID NOT NULL REFERENCES players(player_id),
                phase TEXT NOT NULL DEFAULT 'lobby',
                song JSONB,
                difficulty TEXT NOT NULL DEFAULT 'NORMAL',
                max_players SMALLINT NOT NULL DEFAULT 8,
                current_round_id UUID,
                created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                closed_at TIMESTAMPTZ
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS room_players (
                room_code VARCHAR(6) NOT NULL REFERENCES rooms(room_code) ON DELETE CASCADE,
                player_id UUID NOT NULL REFERENCES players(player_id),
                player_name TEXT NOT NULL,
                is_host BOOLEAN NOT NULL DEFAULT FALSE,
                is_ready BOOLEAN NOT NULL DEFAULT FALSE,
                is_connected BOOLEAN NOT NULL DEFAULT FALSE,
                token_hash TEXT NOT NULL,
                joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                left_at TIMESTAMPTZ,
                PRIMARY KEY (room_code, player_id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS matches (
                round_id UUID PRIMARY KEY,
                room_code VARCHAR(6) NOT NULL REFERENCES rooms(room_code),
                song JSONB NOT NULL,
                difficulty TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'playing',
                started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                completed_at TIMESTAMPTZ
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS match_participants (
                round_id UUID NOT NULL REFERENCES matches(round_id) ON DELETE CASCADE,
                player_id UUID NOT NULL REFERENCES players(player_id),
                player_name TEXT NOT NULL,
                is_host BOOLEAN NOT NULL DEFAULT FALSE,
                submitted BOOLEAN NOT NULL DEFAULT FALSE,
                score BIGINT NOT NULL DEFAULT 0,
                accuracy DOUBLE PRECISION NOT NULL DEFAULT 0,
                max_combo BIGINT NOT NULL DEFAULT 0,
                hits BIGINT NOT NULL DEFAULT 0,
                misses BIGINT NOT NULL DEFAULT 0,
                grade TEXT NOT NULL DEFAULT 'D',
                submitted_at TIMESTAMPTZ,
                PRIMARY KEY (round_id, player_id)
            )
            """,
            "CREATE INDEX IF NOT EXISTS idx_rooms_phase_updated ON rooms(phase, updated_at DESC)",
            "CREATE INDEX IF NOT EXISTS idx_room_players_connected ON room_players(room_code, is_connected)",
            "CREATE INDEX IF NOT EXISTS idx_matches_room_started ON matches(room_code, started_at DESC)",
            "CREATE INDEX IF NOT EXISTS idx_match_participants_player ON match_participants(player_id, submitted)",
        ]
        with self.pool.connection() as conn:
            with conn.transaction():
                for statement in statements:
                    conn.execute(statement)

    @staticmethod
    def _token_hash(token: str) -> str:
        return hashlib.sha256(token.encode("utf-8")).hexdigest()

    @staticmethod
    def _upsert_player(conn: Any, player_id: str, name: str) -> None:
        conn.execute(
            """
            INSERT INTO players (player_id, display_name)
            VALUES (%s, %s)
            ON CONFLICT (player_id) DO UPDATE
            SET display_name = EXCLUDED.display_name, last_seen_at = NOW()
            """,
            (player_id, name),
        )

    def create_room(self, player_id: str, name: str) -> dict[str, Any]:
        token = secrets.token_urlsafe(32)
        token_hash = self._token_hash(token)
        with self.pool.connection() as conn:
            with conn.transaction():
                self._upsert_player(conn, player_id, name)
                room_code = ""
                for _ in range(30):
                    candidate = f"{secrets.randbelow(1_000_000):06d}"
                    created = conn.execute(
                        """
                        INSERT INTO rooms (room_code, host_player_id)
                        VALUES (%s, %s)
                        ON CONFLICT (room_code) DO NOTHING
                        RETURNING room_code
                        """,
                        (candidate, player_id),
                    ).fetchone()
                    if created:
                        room_code = candidate
                        break
                if not room_code:
                    raise StoreError("Could not reserve a room code. Try again.", 503)
                conn.execute(
                    """
                    INSERT INTO room_players
                        (room_code, player_id, player_name, is_host, is_ready,
                         is_connected, token_hash)
                    VALUES (%s, %s, %s, TRUE, FALSE, TRUE, %s)
                    """,
                    (room_code, player_id, name, token_hash),
                )
        return {"room_code": room_code, "player_id": player_id, "player_token": token}

    def join_room(
        self, room_code: str, player_id: str, name: str, existing_token: str = ""
    ) -> dict[str, Any]:
        token = existing_token or secrets.token_urlsafe(32)
        token_hash = self._token_hash(token)
        with self.pool.connection() as conn:
            with conn.transaction():
                self._upsert_player(conn, player_id, name)
                room = conn.execute(
                    "SELECT * FROM rooms WHERE room_code = %s FOR UPDATE", (room_code,)
                ).fetchone()
                if not room or room["closed_at"] is not None:
                    raise StoreError("Room not found. Check the room code.", 404)

                existing = conn.execute(
                    """
                    SELECT token_hash, is_host FROM room_players
                    WHERE room_code = %s AND player_id = %s
                    FOR UPDATE
                    """,
                    (room_code, player_id),
                ).fetchone()
                if room["phase"] != "lobby" and not (
                    room["phase"] == "results" and existing is not None
                ):
                    raise StoreError("A battle is active. New players can join after the host returns to the room.", 409)

                is_host = False
                if existing:
                    if not existing_token or not secrets.compare_digest(existing["token_hash"], token_hash):
                        raise StoreError("This player already belongs to the room. Rejoin with its saved session.", 403)
                    is_host = bool(existing["is_host"])
                    conn.execute(
                        """
                        UPDATE room_players
                        SET player_name = %s, is_connected = TRUE, left_at = NULL,
                            last_seen_at = NOW(), is_ready = FALSE
                        WHERE room_code = %s AND player_id = %s
                        """,
                        (name, room_code, player_id),
                    )
                else:
                    count = conn.execute(
                        """
                        SELECT COUNT(*) AS total FROM room_players
                        WHERE room_code = %s AND is_connected = TRUE AND left_at IS NULL AND last_seen_at > NOW() - INTERVAL '90 seconds'
                        """,
                        (room_code,),
                    ).fetchone()["total"]
                    if count >= room["max_players"]:
                        raise StoreError("Room is full.", 409)
                    conn.execute(
                        """
                        INSERT INTO room_players
                            (room_code, player_id, player_name, is_host, is_ready,
                             is_connected, token_hash)
                        VALUES (%s, %s, %s, FALSE, FALSE, TRUE, %s)
                        """,
                        (room_code, player_id, name, token_hash),
                    )
                conn.execute("UPDATE rooms SET updated_at = NOW() WHERE room_code = %s", (room_code,))
        return {"room_code": room_code, "player_id": player_id, "player_token": token, "is_host": is_host}

    def room_state(self, room_code: str) -> dict[str, Any] | None:
        with self.pool.connection() as conn:
            room = conn.execute(
                """
                SELECT r.*,
                    (SELECT COUNT(*) FROM room_players rp
                     WHERE rp.room_code = r.room_code AND rp.is_connected = TRUE
                       AND rp.left_at IS NULL AND rp.last_seen_at > NOW() - INTERVAL '90 seconds') AS player_count
                FROM rooms r WHERE r.room_code = %s
                """,
                (room_code,),
            ).fetchone()
            if not room:
                return None
            players = conn.execute(
                """
                SELECT rp.player_id::text AS id, rp.player_name AS name,
                       rp.is_host AS host, rp.is_ready AS ready, rp.is_connected AS connected,
                       COALESCE(mp.submitted, FALSE) AS finished
                FROM room_players rp
                LEFT JOIN match_participants mp
                  ON mp.round_id = %s AND mp.player_id = rp.player_id
                WHERE rp.room_code = %s AND rp.left_at IS NULL AND rp.is_connected = TRUE AND rp.last_seen_at > NOW() - INTERVAL '90 seconds'
                ORDER BY rp.is_host DESC, rp.joined_at ASC
                """,
                (room["current_round_id"], room_code),
            ).fetchall()
        return {
            "type": "room_state",
            "room_code": room["room_code"],
            "host_id": str(room["host_player_id"]),
            "phase": room["phase"],
            "song": room["song"],
            "difficulty": room["difficulty"],
            "player_count": room["player_count"],
            "max_players": room["max_players"],
            "players": players,
        }

    def current_results(self, room_code: str) -> list[dict[str, Any]] | None:
        with self.pool.connection() as conn:
            room = conn.execute(
                """
                SELECT phase, current_round_id FROM rooms WHERE room_code = %s
                """,
                (room_code,),
            ).fetchone()
            if not room or room["phase"] != "results" or not room["current_round_id"]:
                return None
            return self._results(conn, room["current_round_id"])

    def list_rooms(self) -> list[dict[str, Any]]:
        with self.pool.connection() as conn:
            rows = conn.execute(
                """
                SELECT r.room_code, host.player_name AS host_name,
                       r.phase, r.song, r.difficulty, r.max_players, r.updated_at,
                       COUNT(*) FILTER (WHERE rp.is_connected = TRUE AND rp.left_at IS NULL AND rp.last_seen_at > NOW() - INTERVAL '90 seconds')
                         AS player_count
                FROM rooms r
                JOIN room_players host
                  ON host.room_code = r.room_code AND host.is_host = TRUE
                LEFT JOIN room_players rp ON rp.room_code = r.room_code
                WHERE r.closed_at IS NULL
                  AND r.phase IN ('lobby', 'playing')
                  AND r.updated_at > NOW() - INTERVAL '3 minutes'
                  AND host.is_connected = TRUE
                  AND host.left_at IS NULL AND host.last_seen_at > NOW() - INTERVAL '90 seconds'
                GROUP BY r.room_code, host.player_name
                ORDER BY player_count ASC, host_name ASC
                LIMIT 100
                """
            ).fetchall()
        return [
            {
                "room_code": row["room_code"],
                "host_name": row["host_name"],
                "player_count": row["player_count"],
                "max_players": row["max_players"],
                "phase": row["phase"],
                "song_title": (row["song"] or {}).get("title", ""),
                "difficulty": row["difficulty"],
                "updated_at": row["updated_at"].isoformat(),
            }
            for row in rows
        ]

    def select_song(self, room_code: str, player_id: str, song: dict[str, Any], difficulty: str) -> None:
        with self.pool.connection() as conn:
            with conn.transaction():
                room = conn.execute(
                    "SELECT * FROM rooms WHERE room_code = %s FOR UPDATE", (room_code,)
                ).fetchone()
                self._require_host(room, player_id)
                if room["phase"] != "lobby":
                    raise StoreError("Song selection is only available in the room.", 409)
                changed = (room["song"] or {}).get("key") != song["key"] or room["difficulty"] != difficulty
                conn.execute(
                    """
                    UPDATE rooms SET song = %s, difficulty = %s, updated_at = NOW()
                    WHERE room_code = %s
                    """,
                    (Jsonb(song), difficulty, room_code),
                )
                if changed:
                    conn.execute(
                        """
                        UPDATE room_players SET is_ready = FALSE
                        WHERE room_code = %s AND left_at IS NULL
                        """,
                        (room_code,),
                    )

    def set_ready(self, room_code: str, player_id: str, ready: bool, song_key: str) -> None:
        with self.pool.connection() as conn:
            with conn.transaction():
                room = conn.execute(
                    "SELECT song, phase FROM rooms WHERE room_code = %s FOR UPDATE", (room_code,)
                ).fetchone()
                if not room:
                    raise StoreError("Room not found.", 404)
                song = room["song"] or {}
                value = bool(ready) and room["phase"] == "lobby" and song.get("key") == song_key
                updated = conn.execute(
                    """
                    UPDATE room_players SET is_ready = %s, last_seen_at = NOW()
                    WHERE room_code = %s AND player_id = %s
                      AND is_connected = TRUE AND left_at IS NULL
                      AND last_seen_at > NOW() - INTERVAL '90 seconds'
                    RETURNING player_id
                    """,
                    (value, room_code, player_id),
                ).fetchone()
                if not updated:
                    raise StoreError("Player is not connected to this room.", 403)
                conn.execute("UPDATE rooms SET updated_at = NOW() WHERE room_code = %s", (room_code,))

    @staticmethod
    def _require_host(room: dict[str, Any] | None, player_id: str) -> None:
        if not room:
            raise StoreError("Room not found.", 404)
        if str(room["host_player_id"]) != player_id:
            raise StoreError("Only the room host can do that.", 403)

    def start_battle(self, room_code: str, player_id: str, delay_ms: int) -> dict[str, Any]:
        round_id = str(uuid.uuid4())
        with self.pool.connection() as conn:
            with conn.transaction():
                room = conn.execute(
                    "SELECT * FROM rooms WHERE room_code = %s FOR UPDATE", (room_code,)
                ).fetchone()
                self._require_host(room, player_id)
                if room["phase"] != "lobby" or not room["song"]:
                    raise StoreError("Select a song first.", 409)
                participants = conn.execute(
                    """
                    SELECT rp.player_id, rp.player_name, rp.is_host, rp.is_ready
                    FROM room_players rp
                    WHERE rp.room_code = %s AND rp.is_connected = TRUE AND rp.left_at IS NULL AND rp.last_seen_at > NOW() - INTERVAL '90 seconds'
                    ORDER BY rp.is_host DESC, rp.joined_at
                    """,
                    (room_code,),
                ).fetchall()
                if len(participants) < 2:
                    raise StoreError("At least two connected players are required.", 409)
                not_ready = [row["player_name"] for row in participants if not row["is_ready"]]
                if not_ready:
                    raise StoreError("Waiting for: " + ", ".join(not_ready), 409)
                conn.execute(
                    """
                    INSERT INTO matches (round_id, room_code, song, difficulty)
                    VALUES (%s, %s, %s, %s)
                    """,
                    (round_id, room_code, Jsonb(room["song"]), room["difficulty"]),
                )
                for participant in participants:
                    conn.execute(
                        """
                        INSERT INTO match_participants
                            (round_id, player_id, player_name, is_host)
                        VALUES (%s, %s, %s, %s)
                        """,
                        (round_id, participant["player_id"], participant["player_name"], participant["is_host"]),
                    )
                conn.execute(
                    """
                    UPDATE rooms SET phase = 'playing', current_round_id = %s, updated_at = NOW()
                    WHERE room_code = %s
                    """,
                    (round_id, room_code),
                )
        return {
            "type": "battle_start",
            "round_id": round_id,
            "song": room["song"],
            "difficulty": room["difficulty"],
            "start_delay_ms": delay_ms,
        }

    def finish_battle(self, room_code: str, player_id: str, result: dict[str, Any]) -> list[dict[str, Any]] | None:
        with self.pool.connection() as conn:
            with conn.transaction():
                room = conn.execute(
                    "SELECT phase, current_round_id FROM rooms WHERE room_code = %s FOR UPDATE",
                    (room_code,),
                ).fetchone()
                if not room or room["phase"] != "playing" or not room["current_round_id"]:
                    return None
                round_id = room["current_round_id"]
                conn.execute(
                    """
                    UPDATE match_participants
                    SET submitted = TRUE, score = %s, accuracy = %s, max_combo = %s,
                        hits = %s, misses = %s, grade = %s, submitted_at = NOW()
                    WHERE round_id = %s AND player_id = %s AND submitted = FALSE
                    """,
                    (
                        result["score"], result["accuracy"], result["max_combo"],
                        result["hits"], result["misses"], result["grade"], round_id, player_id,
                    ),
                )
                pending = conn.execute(
                    "SELECT COUNT(*) AS total FROM match_participants WHERE round_id = %s AND submitted = FALSE",
                    (round_id,),
                ).fetchone()["total"]
                conn.execute("UPDATE rooms SET updated_at = NOW() WHERE room_code = %s", (room_code,))
                if pending:
                    return None
                conn.execute(
                    "UPDATE matches SET status = 'completed', completed_at = NOW() WHERE round_id = %s",
                    (round_id,),
                )
                conn.execute(
                    "UPDATE rooms SET phase = 'results', updated_at = NOW() WHERE room_code = %s",
                    (room_code,),
                )
                return self._results(conn, round_id)

    def _results(self, conn: Any, round_id: Any) -> list[dict[str, Any]]:
        rows = conn.execute(
            """
            SELECT player_id::text AS player_id, player_name, score, accuracy,
                   max_combo, hits, misses, grade, is_host
            FROM match_participants WHERE round_id = %s
            ORDER BY score DESC, accuracy DESC, max_combo DESC, LOWER(player_name) ASC
            """,
            (round_id,),
        ).fetchall()
        return rows

    def return_lobby(self, room_code: str, player_id: str) -> None:
        with self.pool.connection() as conn:
            with conn.transaction():
                room = conn.execute(
                    "SELECT * FROM rooms WHERE room_code = %s FOR UPDATE", (room_code,)
                ).fetchone()
                self._require_host(room, player_id)
                if room["phase"] != "results":
                    raise StoreError("The results screen is not active.", 409)
                conn.execute(
                    """
                    UPDATE rooms SET phase = 'lobby', current_round_id = NULL, updated_at = NOW()
                    WHERE room_code = %s
                    """,
                    (room_code,),
                )
                conn.execute(
                    """
                    UPDATE room_players SET is_ready = FALSE
                    WHERE room_code = %s AND left_at IS NULL
                    """,
                    (room_code,),
                )

    def heartbeat(self, room_code: str, player_id: str) -> None:
        with self.pool.connection() as conn:
            with conn.transaction():
                conn.execute(
                    """
                    UPDATE room_players SET last_seen_at = NOW()
                    WHERE room_code = %s AND player_id = %s AND is_connected = TRUE
                    """,
                    (room_code, player_id),
                )
                conn.execute("UPDATE players SET last_seen_at = NOW() WHERE player_id = %s", (player_id,))
                conn.execute("UPDATE rooms SET updated_at = NOW() WHERE room_code = %s", (room_code,))

    def leave_player(self, room_code: str, player_id: str, graceful: bool) -> dict[str, Any]:
        with self.pool.connection() as conn:
            with conn.transaction():
                room = conn.execute(
                    "SELECT * FROM rooms WHERE room_code = %s FOR UPDATE", (room_code,)
                ).fetchone()
                if not room:
                    return {"closed": False, "results": None}
                member = conn.execute(
                    """
                    SELECT is_host FROM room_players
                    WHERE room_code = %s AND player_id = %s FOR UPDATE
                    """,
                    (room_code, player_id),
                ).fetchone()
                if not member:
                    return {"closed": False, "results": None}
                if member["is_host"] and graceful:
                    conn.execute(
                        "UPDATE rooms SET phase = 'closed', closed_at = NOW(), updated_at = NOW() WHERE room_code = %s",
                        (room_code,),
                    )
                    conn.execute(
                        "UPDATE room_players SET is_connected = FALSE, left_at = COALESCE(left_at, NOW()), is_ready = FALSE WHERE room_code = %s",
                        (room_code,),
                    )
                    if room["current_round_id"]:
                        conn.execute(
                            "UPDATE matches SET status = 'abandoned', completed_at = NOW() WHERE round_id = %s AND status = 'playing'",
                            (room["current_round_id"],),
                        )
                    return {"closed": True, "results": None}

                conn.execute(
                    """
                    UPDATE room_players SET is_connected = FALSE, is_ready = FALSE,
                        left_at = CASE WHEN %s THEN NOW() ELSE left_at END
                    WHERE room_code = %s AND player_id = %s
                    """,
                    (graceful, room_code, player_id),
                )
                results = None
                if room["phase"] == "playing" and room["current_round_id"]:
                    conn.execute(
                        """
                        UPDATE match_participants
                        SET submitted = TRUE, score = 0, accuracy = 0, max_combo = 0,
                            hits = 0, misses = 0, grade = 'D', submitted_at = NOW()
                        WHERE round_id = %s AND player_id = %s AND submitted = FALSE
                        """,
                        (room["current_round_id"], player_id),
                    )
                    pending = conn.execute(
                        "SELECT COUNT(*) AS total FROM match_participants WHERE round_id = %s AND submitted = FALSE",
                        (room["current_round_id"],),
                    ).fetchone()["total"]
                    if pending == 0:
                        conn.execute(
                            "UPDATE matches SET status = 'completed', completed_at = NOW() WHERE round_id = %s",
                            (room["current_round_id"],),
                        )
                        conn.execute(
                            "UPDATE rooms SET phase = 'results', updated_at = NOW() WHERE room_code = %s",
                            (room_code,),
                        )
                        results = self._results(conn, room["current_round_id"])
                conn.execute("UPDATE rooms SET updated_at = NOW() WHERE room_code = %s", (room_code,))
                return {"closed": False, "results": results}

    def leaderboard(self, limit: int = 100) -> list[dict[str, Any]]:
        with self.pool.connection() as conn:
            return conn.execute(
                """
                SELECT mp.player_id::text AS player_id,
                       MAX(mp.player_name) AS player_name,
                       COUNT(*) AS matches_played,
                       SUM(mp.score) AS total_score,
                       MAX(mp.score) AS best_score,
                       ROUND(AVG(mp.accuracy)::numeric, 2) AS average_accuracy,
                       MAX(mp.max_combo) AS best_combo
                FROM match_participants mp
                JOIN matches m ON m.round_id = mp.round_id AND m.status = 'completed'
                WHERE mp.submitted = TRUE
                GROUP BY mp.player_id
                ORDER BY total_score DESC, best_score DESC, average_accuracy DESC
                LIMIT %s
                """,
                (max(1, min(limit, 100)),),
            ).fetchall()
