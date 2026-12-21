"""Render-hosted REST and WebSocket API for RhythmGame multiplayer."""
from __future__ import annotations

import asyncio
import os
import re
import uuid
from contextlib import asynccontextmanager
from dataclasses import dataclass
from typing import Any

from fastapi import FastAPI, HTTPException, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware

from .store import MultiplayerStore, StoreError

MAX_PLAYERS = 8
START_DELAY_MS = 10_000
CODE_RE = re.compile(r"^[0-9]{6}$")
NAME_LIMIT = 16

@dataclass
class PlayerSession:
    room_code: str
    player_id: str
    player_token: str
    is_host: bool


def clean_name(value: Any) -> str:
    name = " ".join(str(value or "PLAYER").split())[:NAME_LIMIT]
    return name or "PLAYER"


def valid_player_id(value: Any) -> str:
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        raise StoreError("Invalid player identity. Restart the app and try again.") from None


def normalise_song(value: Any) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise StoreError("Invalid song selection.")
    key = str(value.get("key", "")).strip()[:200]
    title = str(value.get("title", "")).strip()[:160]
    kind = str(value.get("kind", "")).strip().lower()
    if not key or not title or kind not in ("local", "youtube"):
        raise StoreError("Song needs a valid library entry.")
    song: dict[str, Any] = {"key": key, "title": title, "kind": kind}
    if kind == "youtube":
        video_id = str(value.get("video_id", "")).strip()
        if len(video_id) != 11 or not all(c.isalnum() or c in "_-" for c in video_id):
            raise StoreError("Invalid YouTube video ID.")
        song["video_id"] = video_id
        song["url"] = str(value.get("url", ""))[:500]
        try:
            seconds = float(value.get("start_seconds", 0.0))
            if not 0 <= seconds <= 86_400 or seconds != seconds:
                seconds = 0.0
        except (TypeError, ValueError, OverflowError):
            seconds = 0.0
        song["start_seconds"] = seconds
    return song


def safe_int(value: Any, maximum: int = 2_000_000_000) -> int:
    try:
        return min(max(int(value), 0), maximum)
    except (TypeError, ValueError, OverflowError):
        return 0


def safe_float(value: Any, maximum: float = 100.0) -> float:
    try:
        result = float(value)
        if result != result or result in (float("inf"), float("-inf")):
            return 0.0
        return min(max(result, 0.0), maximum)
    except (TypeError, ValueError, OverflowError):
        return 0.0


def clean_result(message: dict[str, Any]) -> dict[str, Any]:
    grade = str(message.get("grade", "D")).upper()[:2]
    if grade not in ("S", "A", "B", "C", "D"):
        grade = "D"
    return {
        "score": safe_int(message.get("score")),
        "accuracy": safe_float(message.get("accuracy")),
        "max_combo": safe_int(message.get("max_combo")),
        "hits": safe_int(message.get("hits")),
        "misses": safe_int(message.get("misses")),
        "grade": grade,
    }


@asynccontextmanager
async def lifespan(app: FastAPI):
    database_url = os.environ.get("DATABASE_URL", "").strip()
    store = MultiplayerStore(database_url) if database_url else None
    app.state.store = store
    if store:
        await asyncio.to_thread(store.open)
    try:
        yield
    finally:
        if store:
            await asyncio.to_thread(store.close)


app = FastAPI(title="RhythmGame Multiplayer API", version="2.0.0", lifespan=lifespan)
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["*"],
)

CONNECTIONS: dict[str, dict[str, WebSocket]] = {}
CONNECTIONS_LOCK = asyncio.Lock()
ROOM_LOCKS: dict[str, asyncio.Lock] = {}


def get_store() -> MultiplayerStore:
    store = getattr(app.state, "store", None)
    if store is None:
        raise HTTPException(status_code=503, detail="Multiplayer database is not configured.")
    return store


def room_lock(room_code: str) -> asyncio.Lock:
    if room_code not in ROOM_LOCKS:
        ROOM_LOCKS[room_code] = asyncio.Lock()
    return ROOM_LOCKS[room_code]


async def send_json(websocket: WebSocket, payload: dict[str, Any]) -> bool:
    try:
        await websocket.send_json(payload)
        return True
    except Exception:
        return False


async def broadcast_room(room_code: str, payload: dict[str, Any]) -> None:
    async with CONNECTIONS_LOCK:
        sockets = list(CONNECTIONS.get(room_code, {}).values())
    if sockets:
        await asyncio.gather(*(send_json(socket, payload) for socket in sockets))


async def broadcast_state(room_code: str) -> None:
    store = getattr(app.state, "store", None)
    if store is None:
        return
    state = await asyncio.to_thread(store.room_state, room_code)
    if state:
        await broadcast_room(room_code, state)


async def register_socket(session: PlayerSession, websocket: WebSocket) -> None:
    async with CONNECTIONS_LOCK:
        CONNECTIONS.setdefault(session.room_code, {})[session.player_id] = websocket


async def unregister_socket(session: PlayerSession, websocket: WebSocket) -> None:
    async with CONNECTIONS_LOCK:
        room = CONNECTIONS.get(session.room_code)
        if room and room.get(session.player_id) is websocket:
            room.pop(session.player_id, None)
            if not room:
                CONNECTIONS.pop(session.room_code, None)


@app.get("/health")
def health() -> dict[str, Any]:
    store = getattr(app.state, "store", None)
    if store is None:
        raise HTTPException(status_code=503, detail="Multiplayer database is not configured.")
    try:
        ready = store.ping()
    except Exception:
        raise HTTPException(status_code=503, detail="Multiplayer database is unavailable.") from None
    if not ready:
        raise HTTPException(status_code=503, detail="Multiplayer database is unavailable.")
    return {"ok": True, "database_configured": True, "database_ready": True,
            "service": "rhythmgame-multiplayer"}


@app.get("/v1/rooms")
def public_rooms() -> dict[str, Any]:
    store = get_store()
    from datetime import datetime, timezone
    return {"rooms": store.list_rooms(), "server_time": datetime.now(timezone.utc).timestamp()}


@app.get("/v1/leaderboard")
def leaderboard(limit: int = 100) -> dict[str, Any]:
    return {"players": get_store().leaderboard(limit)}


async def process_message(
    session: PlayerSession,
    websocket: WebSocket,
    message: dict[str, Any],
) -> bool:
    """Process one authenticated room message. False means close this socket."""
    store = get_store()
    message_type = str(message.get("type", ""))[:40]
    lock = room_lock(session.room_code)

    if message_type == "ping":
        await asyncio.to_thread(store.heartbeat, session.room_code, session.player_id)
        await send_json(websocket, {"type": "pong"})
        return True

    async with lock:
        try:
            if message_type == "select_song":
                if not session.is_host:
                    raise StoreError("Only the room host can select a song.", 403)
                song = normalise_song(message.get("song"))
                difficulty = str(message.get("difficulty", "NORMAL")).upper()
                if difficulty not in ("EASY", "NORMAL", "HARD"):
                    difficulty = "NORMAL"
                await asyncio.to_thread(
                    store.select_song, session.room_code, session.player_id, song, difficulty
                )
                await broadcast_state(session.room_code)
                return True

            if message_type == "ready":
                key = str(message.get("song_key", ""))[:200]
                await asyncio.to_thread(
                    store.set_ready, session.room_code, session.player_id,
                    bool(message.get("ready", False)), key
                )
                await broadcast_state(session.room_code)
                return True

            if message_type == "start_battle":
                if not session.is_host:
                    raise StoreError("Only the room host can start the battle.", 403)
                event = await asyncio.to_thread(
                    store.start_battle, session.room_code, session.player_id, START_DELAY_MS
                )
                await broadcast_room(session.room_code, event)
                await broadcast_state(session.room_code)
                return True

            if message_type == "finish_battle":
                result = clean_result(message)
                results = await asyncio.to_thread(
                    store.finish_battle, session.room_code, session.player_id, result
                )
                if results is not None:
                    await broadcast_room(session.room_code, {
                        "type": "battle_results", "results": results
                    })
                    await broadcast_state(session.room_code)
                return True

            if message_type == "return_lobby":
                if not session.is_host:
                    raise StoreError("Only the room host can return everyone to the room.", 403)
                await asyncio.to_thread(store.return_lobby, session.room_code, session.player_id)
                await broadcast_state(session.room_code)
                return True

            if message_type == "leave_room":
                outcome = await asyncio.to_thread(
                    store.leave_player, session.room_code, session.player_id, True
                )
                if outcome["closed"]:
                    await broadcast_room(session.room_code, {
                        "type": "room_closed", "message": "The room host closed the room."
                    })
                    async with CONNECTIONS_LOCK:
                        sockets = list(CONNECTIONS.pop(session.room_code, {}).values())
                    for socket in sockets:
                        try:
                            await socket.close(code=1000, reason="Room closed")
                        except Exception:
                            pass
                else:
                    if outcome.get("results") is not None:
                        await broadcast_room(session.room_code, {
                            "type": "battle_results", "results": outcome["results"]
                        })
                    await broadcast_state(session.room_code)
                return False

            raise StoreError("Unknown multiplayer command.")
        except StoreError as error:
            await send_json(websocket, {"type": "error", "message": str(error)})
            return True


async def establish_session(
    websocket: WebSocket,
    initial: dict[str, Any],
    store: MultiplayerStore,
) -> PlayerSession:
    message_type = str(initial.get("type", ""))
    player_id = valid_player_id(initial.get("player_id"))
    name = clean_name(initial.get("player_name"))
    if message_type == "create_room":
        details = await asyncio.to_thread(store.create_room, player_id, name)
        session = PlayerSession(details["room_code"], player_id, details["player_token"], True)
        await websocket.send_json({
            "type": "room_created",
            "room_code": session.room_code,
            "player_id": player_id,
            "player_token": session.player_token,
        })
        return session
    if message_type == "join_room":
        room_code = str(initial.get("room_code", "")).strip()
        if not CODE_RE.fullmatch(room_code):
            raise StoreError("Enter a valid six-digit room code.")
        existing_token = str(initial.get("player_token", ""))[:256]
        details = await asyncio.to_thread(
            store.join_room, room_code, player_id, name, existing_token
        )
        session = PlayerSession(room_code, player_id, details["player_token"], bool(details["is_host"]))
        await websocket.send_json({
            "type": "room_joined",
            "room_code": room_code,
            "player_id": player_id,
            "player_token": session.player_token,
            "is_host": session.is_host,
        })
        return session
    raise StoreError("Create or join a room first.")


@app.websocket("/v1/ws")
async def multiplayer_socket(websocket: WebSocket) -> None:
    await websocket.accept()
    store = getattr(app.state, "store", None)
    if store is None:
        await send_json(websocket, {"type": "error", "message": "Multiplayer database is not configured."})
        await websocket.close(code=1011)
        return

    session: PlayerSession | None = None
    graceful_leave = False
    try:
        try:
            initial = await asyncio.wait_for(websocket.receive_json(), timeout=15)
        except asyncio.TimeoutError:
            await send_json(websocket, {"type": "error", "message": "Room handshake timed out."})
            await websocket.close(code=1008)
            return
        if not isinstance(initial, dict):
            raise StoreError("Invalid room handshake.")
        session = await establish_session(websocket, initial, store)
        await register_socket(session, websocket)
        await broadcast_state(session.room_code)
        current_state = await asyncio.to_thread(store.room_state, session.room_code)
        if current_state and current_state["phase"] == "results":
            saved_results = await asyncio.to_thread(store.current_results, session.room_code)
            if saved_results is not None:
                await send_json(websocket, {
                    "type": "battle_results", "results": saved_results
                })

        while True:
            message = await websocket.receive_json()
            if not isinstance(message, dict):
                await send_json(websocket, {"type": "error", "message": "Invalid message."})
                continue
            keep_open = await process_message(session, websocket, message)
            if not keep_open:
                graceful_leave = True
                break
    except WebSocketDisconnect:
        pass
    except StoreError as error:
        await send_json(websocket, {"type": "error", "message": str(error)})
        try:
            await websocket.close(code=1008)
        except Exception:
            pass
    except Exception as error:
        print(f"Multiplayer WebSocket error: {type(error).__name__}: {error}")
        try:
            await websocket.close(code=1011)
        except Exception:
            pass
    finally:
        if session:
            await unregister_socket(session, websocket)
            if not graceful_leave:
                try:
                    async with room_lock(session.room_code):
                        outcome = await asyncio.to_thread(
                            store.leave_player, session.room_code, session.player_id, False
                        )
                        if outcome.get("results") is not None:
                            await broadcast_room(session.room_code, {
                                "type": "battle_results", "results": outcome["results"]
                            })
                        await broadcast_state(session.room_code)
                except Exception as error:
                    print(f"Could not persist multiplayer disconnect: {type(error).__name__}: {error}")
