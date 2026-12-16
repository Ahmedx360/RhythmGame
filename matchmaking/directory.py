#!/usr/bin/env python3
"""Small public rendezvous directory for player-hosted RhythmGame rooms.

The directory stores only transient room listings. Match traffic and scores stay
on the Windows host. Deploy behind HTTPS (for example, Render).
"""
from __future__ import annotations

import json
import os
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import urlparse

ROOM_TTL_SECONDS = 50
ROOMS: dict[str, dict[str, Any]] = {}
LOCK = threading.Lock()
CODE_RE = re.compile(r"^[0-9]{6}$")


def public_room(room: dict[str, Any]) -> dict[str, Any]:
    return {key: room[key] for key in (
        "room_code", "host_name", "host_address", "tcp_port",
        "player_count", "max_players", "phase", "song_title", "updated_at"
    )}


class Handler(BaseHTTPRequestHandler):
    server_version = "RhythmGameDirectory/1.0"

    def log_message(self, fmt: str, *args: Any) -> None:
        # Avoid logging IP addresses or request payloads in the service console.
        print("directory:", fmt % args)

    def _send(self, status: int, payload: dict[str, Any]) -> None:
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
        self.end_headers()
        self.wfile.write(body)

    def _body(self) -> dict[str, Any]:
        length = min(int(self.headers.get("Content-Length", "0")), 16_384)
        raw = self.rfile.read(length)
        value = json.loads(raw.decode("utf-8") or "{}")
        if not isinstance(value, dict):
            raise ValueError("JSON object required")
        return value

    def do_OPTIONS(self) -> None:
        self._send(204, {})

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        if path == "/health":
            self._send(200, {"ok": True})
            return
        if path != "/v1/rooms":
            self._send(404, {"error": "not_found"})
            return
        now = time.time()
        with LOCK:
            expired = [code for code, room in ROOMS.items()
                       if now - room["updated_at"] > ROOM_TTL_SECONDS]
            for code in expired:
                ROOMS.pop(code, None)
            rooms = [public_room(room) for room in ROOMS.values()
                     if room["phase"] == "lobby" and room["player_count"] < room["max_players"]]
        rooms.sort(key=lambda room: (room["player_count"], room["host_name"].lower()))
        self._send(200, {"rooms": rooms, "server_time": now})

    def do_POST(self) -> None:
        if urlparse(self.path).path != "/v1/rooms":
            self._send(404, {"error": "not_found"})
            return
        try:
            data = self._body()
        except Exception:
            self._send(400, {"error": "invalid_json"})
            return
        code = str(data.get("room_code", ""))
        token = str(data.get("host_token", ""))
        if not CODE_RE.fullmatch(code) or len(token) < 24:
            self._send(400, {"error": "invalid_room"})
            return
        try:
            port = int(data.get("tcp_port", 8765))
            count = int(data.get("player_count", 1))
            maximum = int(data.get("max_players", 8))
        except (TypeError, ValueError):
            self._send(400, {"error": "invalid_room"})
            return
        if not 1 <= port <= 65535 or not 1 <= count <= 8 or not 2 <= maximum <= 8:
            self._send(400, {"error": "invalid_room"})
            return
        room = {
            "room_code": code,
            "host_token": token,
            "host_name": " ".join(str(data.get("host_name", "HOST")).split())[:16] or "HOST",
            "host_address": (self.headers.get("X-Forwarded-For", "").split(",")[0].strip()
                             or self.client_address[0]),
            "tcp_port": port,
            "player_count": count,
            "max_players": maximum,
            "phase": str(data.get("phase", "lobby"))[:16],
            "song_title": str(data.get("song_title", ""))[:160],
            "updated_at": time.time(),
        }
        with LOCK:
            current = ROOMS.get(code)
            if current and current["host_token"] != token:
                self._send(409, {"error": "room_code_in_use"})
                return
            ROOMS[code] = room
        self._send(200, {"ok": True, "room": public_room(room)})

    def do_PUT(self) -> None:
        self._update_or_delete(delete=False)

    def do_DELETE(self) -> None:
        self._update_or_delete(delete=True)

    def _update_or_delete(self, delete: bool) -> None:
        parts = urlparse(self.path).path.strip("/").split("/")
        if len(parts) != 3 or parts[:2] != ["v1", "rooms"] or not CODE_RE.fullmatch(parts[2]):
            self._send(404, {"error": "not_found"})
            return
        code = parts[2]
        token = self.headers.get("Authorization", "").removeprefix("Bearer ").strip()
        with LOCK:
            room = ROOMS.get(code)
            if not room or not token or room["host_token"] != token:
                self._send(403, {"error": "forbidden"})
                return
            if delete:
                ROOMS.pop(code, None)
                self._send(200, {"ok": True})
                return
            try:
                data = self._body()
                room["host_name"] = " ".join(str(data.get("host_name", room["host_name"])).split())[:16]
                room["player_count"] = max(1, min(int(data.get("player_count", room["player_count"])), 8))
                room["max_players"] = max(2, min(int(data.get("max_players", room["max_players"])), 8))
                room["phase"] = str(data.get("phase", room["phase"]))[:16]
                room["song_title"] = str(data.get("song_title", room["song_title"]))[:160]
                room["tcp_port"] = max(1, min(int(data.get("tcp_port", room["tcp_port"])), 65535))
                room["host_address"] = (self.headers.get("X-Forwarded-For", "").split(",")[0].strip()
                                        or self.client_address[0])
                room["updated_at"] = time.time()
            except Exception:
                self._send(400, {"error": "invalid_room"})
                return
            self._send(200, {"ok": True, "room": public_room(room)})


def main() -> None:
    port = int(os.environ.get("PORT", "10000"))
    host = os.environ.get("HOST", "0.0.0.0")
    server = ThreadingHTTPServer((host, port), Handler)
    print(f"RhythmGame room directory listening on {host}:{port}")
    server.serve_forever()


if __name__ == "__main__":
    main()
