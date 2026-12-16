#!/usr/bin/env python3
"""LAN-first, player-hosted coordination server for RhythmGame multiplayer."""
from __future__ import annotations
import argparse
import asyncio
import json
import secrets
import socket
import uuid
from dataclasses import dataclass
from typing import Any

from directory_client import DirectoryClient
from history import HistoryStore
from history_dashboard import start_dashboard

MAX_CLIENTS = 8
MAX_LINE_BYTES = 1_048_576
DEFAULT_PORT = 8765
DISCOVERY_PORT = 8766
DISCOVERY_REQUEST = b"RHYTHMGAME_DISCOVER_V1"

def clean_name(value: Any) -> str:
    value = " ".join(str(value or "PLAYER").split())
    return value[:16] or "PLAYER"

def safe_int(value: Any, default: int = 0, maximum: int = 2_000_000_000) -> int:
    try:
        return min(max(int(value), 0), maximum)
    except (TypeError, ValueError, OverflowError):
        return default

def safe_float(value: Any, default: float = 0.0, maximum: float = 100.0) -> float:
    try:
        result = float(value)
        if result != result or result in (float("inf"), float("-inf")):
            return default
        return min(max(result, 0.0), maximum)
    except (TypeError, ValueError, OverflowError):
        return default

@dataclass
class Player:
    client_id: str
    name: str
    writer: asyncio.StreamWriter
    host: bool = False
    ready: bool = False
    result: dict[str, Any] | None = None

class MultiplayerRoomServer:
    """Single-room coordinator. First successful create_room client is host."""
    def __init__(
        self, start_delay_ms: int = 10_000, tcp_port: int = DEFAULT_PORT,
        history_store: HistoryStore | None = None,
        directory_client: DirectoryClient | None = None,
    ) -> None:
        self.players: dict[str, Player] = {}
        self.tcp_port = tcp_port
        self.history_store = history_store
        self.directory_client = directory_client
        self.directory_token: str | None = None
        self.directory_published = False
        self.room_code: str | None = None
        self.host_id: str | None = None
        self.phase = "empty"
        self.song: dict[str, Any] | None = None
        self.difficulty = "NORMAL"
        self.round_id: str | None = None
        self.start_delay_ms = max(4_000, min(start_delay_ms, 30_000))
        self._lock = asyncio.Lock()

    async def handle_connection(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        client_id = uuid.uuid4().hex[:12]
        try:
            while line := await reader.readline():
                if len(line) > MAX_LINE_BYTES:
                    await self._send(writer, {"type": "error", "message": "Message too large."})
                    break
                try:
                    message = json.loads(line.decode("utf-8"))
                    if not isinstance(message, dict):
                        raise ValueError("Message must be a JSON object.")
                except (UnicodeDecodeError, json.JSONDecodeError, ValueError):
                    await self._send(writer, {"type": "error", "message": "Invalid message."})
                    continue
                await self._handle_message(client_id, writer, message)
        except (ConnectionError, asyncio.IncompleteReadError, asyncio.LimitOverrunError):
            pass
        finally:
            await self._remove_player(client_id)
            writer.close()
            try:
                await writer.wait_closed()
            except (ConnectionError, OSError):
                pass

    async def _handle_message(self, client_id: str, writer: asyncio.StreamWriter, message: dict[str, Any]) -> None:
        message_type = str(message.get("type", ""))[:40]
        async with self._lock:
            if message_type == "create_room":
                if self.room_code is not None:
                    await self._send(writer, {"type": "error", "message": "A room is already active on this host."})
                    return
                if len(self.players) >= MAX_CLIENTS:
                    await self._send(writer, {"type": "error", "message": "Room is full."})
                    return
                self.room_code = f"{secrets.randbelow(1_000_000):06d}"
                self.directory_token = secrets.token_urlsafe(32)
                self.directory_published = False
                self.host_id = client_id
                self.phase = "lobby"
                self.players[client_id] = Player(client_id, clean_name(message.get("player_name")), writer, host=True)
                await self._send(writer, {"type": "room_created", "room_code": self.room_code})
                await self._broadcast_state()
                return

            if message_type == "join_room":
                # A connection may join only once, and only between rounds.
                # Without these guards, a host could overwrite its own Player
                # entry and lose host privileges, or a late joiner could enter
                # an active round without being READY (blocking result publish).
                if client_id in self.players:
                    await self._send(writer, {"type": "error", "message": "This connection is already in a room."})
                    return
                requested = str(message.get("room_code", "")).strip()
                if self.room_code is None or requested != self.room_code:
                    await self._send(writer, {"type": "error", "message": "Room not found. Check the room code."})
                    return
                if self.phase != "lobby":
                    await self._send(writer, {"type": "error", "message": "A battle is active. Join after the host returns to the room."})
                    return
                if len(self.players) >= MAX_CLIENTS:
                    await self._send(writer, {"type": "error", "message": f"Room is full (maximum {MAX_CLIENTS})."})
                    return
                self.players[client_id] = Player(client_id, clean_name(message.get("player_name")), writer)
                await self._broadcast_state()
                return

            player = self.players.get(client_id)
            if player is None:
                await self._send(writer, {"type": "error", "message": "Create or join a room first."})
                return

            if message_type == "select_song":
                if not player.host:
                    await self._send(writer, {"type": "error", "message": "Only the room host can select a song."})
                    return
                if self.phase != "lobby":
                    await self._send(writer, {"type": "error", "message": "Song selection is only available in the room."})
                    return
                raw_song = message.get("song")
                if not isinstance(raw_song, dict):
                    await self._send(writer, {"type": "error", "message": "Invalid song selection."})
                    return
                key = str(raw_song.get("key", ""))[:200]
                title = str(raw_song.get("title", ""))[:160]
                kind = str(raw_song.get("kind", ""))[:20]
                if not key or not title or kind not in ("local", "youtube"):
                    await self._send(writer, {"type": "error", "message": "Song needs a valid library entry."})
                    return
                song = {"key": key, "title": title, "kind": kind}
                if kind == "youtube":
                    video_id = str(raw_song.get("video_id", ""))
                    if len(video_id) != 11 or not all(c.isalnum() or c in "_-" for c in video_id):
                        await self._send(writer, {"type": "error", "message": "Invalid YouTube video ID."})
                        return
                    song.update({
                        "video_id": video_id,
                        "url": str(raw_song.get("url", ""))[:500],
                        "start_seconds": safe_float(raw_song.get("start_seconds"), 0.0, 86_400.0),
                    })
                song_changed = self.song is None or self.song.get("key") != key
                next_difficulty = str(message.get("difficulty", "NORMAL")).upper()
                if next_difficulty not in ("EASY", "NORMAL", "HARD"):
                    next_difficulty = "NORMAL"
                difficulty_changed = next_difficulty != self.difficulty
                self.song = song
                self.difficulty = next_difficulty
                # Ready confirms the exact song + difficulty, not merely a room.
                # Any selection change requires every player to confirm again.
                if song_changed or difficulty_changed:
                    for participant in self.players.values():
                        participant.ready = False
                        participant.result = None
                await self._broadcast_state()
                return

            if message_type == "ready":
                if self.phase != "lobby" or self.song is None:
                    return
                ready_for = str(message.get("song_key", ""))
                player.ready = bool(message.get("ready", False)) and ready_for == self.song["key"]
                await self._broadcast_state()
                return

            if message_type == "start_battle":
                if not player.host:
                    await self._send(writer, {"type": "error", "message": "Only the room host can start the battle."})
                    return
                if self.phase != "lobby" or self.song is None:
                    await self._send(writer, {"type": "error", "message": "Select a song first."})
                    return
                if len(self.players) < 2:
                    await self._send(writer, {"type": "error", "message": "At least two players are required."})
                    return
                not_ready = [p.name for p in self.players.values() if not p.ready]
                if not_ready:
                    await self._send(writer, {"type": "error", "message": "Waiting for: " + ", ".join(not_ready)})
                    return
                self.phase = "playing"
                self.round_id = uuid.uuid4().hex[:10]
                for participant in self.players.values():
                    participant.result = None
                await self._broadcast({
                    "type": "battle_start", "round_id": self.round_id,
                    "song": self.song, "difficulty": self.difficulty,
                    "start_delay_ms": self.start_delay_ms,
                })
                await self._broadcast_state()
                return

            if message_type == "finish_battle":
                if self.phase != "playing" or player.result is not None:
                    return
                player.result = {
                    "player_id": player.client_id,
                    "player_name": player.name,
                    "score": safe_int(message.get("score")),
                    "accuracy": safe_float(message.get("accuracy")),
                    "max_combo": safe_int(message.get("max_combo")),
                    "hits": safe_int(message.get("hits")),
                    "misses": safe_int(message.get("misses")),
                    "grade": str(message.get("grade", "D"))[:2],
                    "is_host": player.host,
                }
                if all(p.result is not None for p in self.players.values()):
                    await self._publish_results()
                return

            if message_type == "return_lobby":
                if not player.host:
                    await self._send(writer, {"type": "error", "message": "Only the room host can return everyone to the room."})
                    return
                if self.phase != "results":
                    return
                self.phase = "lobby"
                for participant in self.players.values():
                    participant.ready = False
                    participant.result = None
                await self._broadcast_state()
                return

            if message_type == "leave_room":
                writer.close()
                return
            if message_type == "ping":
                await self._send(writer, {"type": "pong"})

    async def _remove_player(self, client_id: str) -> None:
        async with self._lock:
            player = self.players.pop(client_id, None)
            if player is None:
                return
            if player.host:
                await self._broadcast({"type": "room_closed", "message": "The room host disconnected."})
                for other in list(self.players.values()):
                    other.writer.close()
                self.players.clear()
                self.room_code = None
                self.host_id = None
                self.phase = "empty"
                if self.directory_client and self.directory_token and self.room_code:
                    try:
                        await asyncio.to_thread(
                            self.directory_client.remove, self.room_code, self.directory_token
                        )
                    except Exception as error:
                        print(f"Could not remove room from public directory: {error}")
                self.song = None
                self.round_id = None
                self.directory_token = None
                self.directory_published = False
                return
            if self.room_code is not None:
                await self._broadcast_state()
                if self.phase == "playing" and self.players and all(p.result is not None for p in self.players.values()):
                    await self._publish_results()

    async def _publish_results(self) -> None:
        results = [p.result for p in self.players.values() if p.result is not None]
        results.sort(key=lambda r: (-r["score"], -r["accuracy"], -r["max_combo"], r["player_name"].lower()))
        self.phase = "results"
        if self.history_store is not None:
            try:
                self.history_store.record_match(
                    self.room_code or "",
                    (self.song or {}).get("title", ""),
                    self.difficulty,
                    self.round_id or "",
                    results,
                )
            except Exception as error:
                print(f"Could not save match history: {error}")
        await self._sync_directory()
        await self._broadcast({"type": "battle_results", "results": results})

    def discovery_info(self) -> dict[str, Any] | None:
        """Small LAN-only room advertisement; clients connect over the existing TCP port."""
        if self.room_code is None:
            return None
        host = next((p for p in self.players.values() if p.host), None)
        return {
            "type": "room_found",
            "room_code": self.room_code,
            "host_name": host.name if host else "HOST",
            "player_count": len(self.players),
            "max_players": MAX_CLIENTS,
            "phase": self.phase,
            "song_title": (self.song or {}).get("title", ""),
            "tcp_port": self.tcp_port,
        }

    async def _room_state(self) -> dict[str, Any]:
        return {
            "type": "room_state",
            "room_code": self.room_code,
            "host_id": self.host_id,
            "phase": self.phase,
            "song": self.song,
            "difficulty": self.difficulty,
            "players": [
                {"id": p.client_id, "name": p.name, "host": p.host,
                 "ready": p.ready, "finished": p.result is not None}
                for p in self.players.values()
            ],
        }

    async def _sync_directory(self) -> None:
        if not self.directory_client or not self.directory_token or not self.room_code:
            return
        room = self.discovery_info() or {}
        room["tcp_port"] = self.tcp_port
        try:
            if not self.directory_published:
                await asyncio.to_thread(
                    self.directory_client.publish, room, self.directory_token
                )
                self.directory_published = True
                print("Room registered in the public internet room browser.")
            else:
                await asyncio.to_thread(
                    self.directory_client.update, self.room_code, room, self.directory_token
                )
        except Exception as error:
            print(f"Public room directory is unavailable: {error}")

    async def _broadcast_state(self) -> None:
        await self._sync_directory()
        await self._broadcast(await self._room_state())

    async def _broadcast(self, message: dict[str, Any]) -> None:
        for player in list(self.players.values()):
            try:
                await self._send(player.writer, message)
            except (ConnectionError, OSError):
                pass

    @staticmethod
    async def _send(writer: asyncio.StreamWriter, message: dict[str, Any]) -> None:
        writer.write((json.dumps(message, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8"))
        await writer.drain()

def local_ipv4_addresses() -> list[str]:
    addresses = {"127.0.0.1"}
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            address = info[4][0]
            if not address.startswith("127.") and not address.startswith("169.254."):
                addresses.add(address)
    except OSError:
        pass
    return sorted(addresses)

class RoomDiscoveryProtocol(asyncio.DatagramProtocol):
    """Answers LAN broadcast probes without exposing room details to the internet."""

    def __init__(self, room_server: MultiplayerRoomServer, tcp_port: int) -> None:
        self.room_server = room_server
        self.tcp_port = tcp_port
        self.transport: asyncio.DatagramTransport | None = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self.transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, address: tuple[str, int]) -> None:
        if data.strip() != DISCOVERY_REQUEST or self.transport is None:
            return
        info = self.room_server.discovery_info()
        if info is not None:
            info["tcp_port"] = self.tcp_port
            payload = json.dumps(info, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
            self.transport.sendto(payload, address)


async def _directory_heartbeat(room_server: MultiplayerRoomServer) -> None:
    while True:
        await asyncio.sleep(15)
        await room_server._sync_directory()


async def run_server(host: str, port: int, delay_ms: int) -> None:
    history_store = HistoryStore()
    room_server = MultiplayerRoomServer(
        delay_ms, tcp_port=port, history_store=history_store,
        directory_client=DirectoryClient(),
    )
    try:
        dashboard = start_dashboard(history_store)
    except OSError as error:
        dashboard = None
        print(f"Match history dashboard could not start: {error}")
    server = await asyncio.start_server(room_server.handle_connection, host, port, limit=MAX_LINE_BYTES + 1)
    loop = asyncio.get_running_loop()
    discovery_transport, _ = await loop.create_datagram_endpoint(
        lambda: RoomDiscoveryProtocol(room_server, port),
        local_addr=("0.0.0.0", DISCOVERY_PORT),
        allow_broadcast=True,
    )
    heartbeat_task = asyncio.create_task(_directory_heartbeat(room_server))
    print("RhythmGame multiplayer host is running.")
    print(f"Listening on TCP port {port}.")
    print(f"LAN room discovery is listening on UDP port {DISCOVERY_PORT}.")
    print("Match history dashboard: http://127.0.0.1:8767")
    print(f"Match history database: {history_store.path}")
    print("Connect phones to one of these Windows PC addresses:")
    for address in local_ipv4_addresses():
        print(f"  {address}:{port}")
    print("Create a room from the Multiplayer menu in the Android app.")
    print("Keep this window open while the room is active. Press Ctrl+C to stop.")
    try:
        async with server:
            await server.serve_forever()
    finally:
        heartbeat_task.cancel()
        discovery_transport.close()
        if dashboard is not None:
            dashboard.shutdown()

def main() -> None:
    parser = argparse.ArgumentParser(description="RhythmGame player-hosted multiplayer room server")
    parser.add_argument("--host", default="0.0.0.0", help="Bind address (default: all interfaces)")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT)
    parser.add_argument("--start-delay-ms", type=int, default=10_000)
    args = parser.parse_args()
    try:
        asyncio.run(run_server(args.host, args.port, args.start_delay_ms))
    except KeyboardInterrupt:
        print("\nRhythmGame multiplayer host stopped.")

if __name__ == "__main__":
    main()
