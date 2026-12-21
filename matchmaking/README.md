# Render multiplayer service

This service is the authoritative online multiplayer backend for the Android
RhythmGame client. The Windows-hosted TCP server and LAN broadcast discovery
have been removed from this branch.

## Components

- `server.py`: FastAPI REST API and secure WebSocket room coordinator.
- `store.py`: PostgreSQL persistence for player profiles, rooms, room
  membership/session tokens, matches, match participants and submitted scores.
- `/v1/rooms`: public online-room browser.
- `/v1/ws`: authenticated room session over WebSocket.
- `/v1/leaderboard`: aggregate stored match scores by player.

The audio/video remains on each phone. Every player needs the selected song and
matching chart in their own Android Collection. Render coordinates the game;
it does not stream songs or charts.

## Render deployment

The root `render.yaml` keeps the existing service name
`rhythmgame-matchmaking`, switches its start command to Uvicorn/FastAPI, adds
the `DATABASE_URL` reference, and defines `rhythmgame-multiplayer-db`.

1. In the Render Dashboard, open the Blueprint connected to this repository
   and sync it from branch `ui-modernize`.
2. Review the proposed changes. The blueprint adds a Render Postgres database
   and connects its internal connection string to the existing service as
   `DATABASE_URL`.
3. After the database is available, manually deploy the
   `rhythmgame-matchmaking` web service. Automatic deployment remains disabled
   in the blueprint.
4. Confirm `https://rhythmgame-matchmaking.onrender.com/health` responds and
   reports `database_configured: true`.

The database uses Render's smallest paid Postgres compute plan
(`0.1c-256mb`; currently listed at $6/month). This is intentional: Render's
free Postgres databases expire after 30 days and are not suitable as permanent
match history storage. The existing web service remains on its current free
plan in the blueprint.

## Data model

- `players`: persistent per-install player identity and display name.
- `rooms`: six-digit room code, host, current song/difficulty, phase and
  timestamps.
- `room_players`: room membership, readiness, connection state and a
  hash of the per-room session token.
- `matches`: each battle round and its selected song/difficulty.
- `match_participants`: one persisted score submission per player per round,
  including score, accuracy, combo, hits, misses and grade.

The database is initialized idempotently when the API starts. Room membership
and match state are read from Postgres; active WebSocket objects are held by
the web-service process to broadcast state to connected phones. Keep this
service at one instance for this first implementation. Scaling to multiple
instances requires shared cross-instance pub/sub (for example Render Key
Value/Redis or Postgres notifications), because WebSocket connections are
owned by the instance that accepted them.

## API

- `GET /health`
- `GET /v1/rooms`
- `GET /v1/leaderboard?limit=100`
- `wss://rhythmgame-matchmaking.onrender.com/v1/ws`

WebSocket clients begin with a `create_room` or `join_room` JSON message.
Each room session receives a player token. The Android app stores that token
locally and sends it when manually rejoining the same room after a disconnect.
Automatic reconnect/backoff is not implemented yet. Subsequent messages support
song selection, ready state, battle start, score submission, return to lobby,
leave and heartbeat.

## Trust and scoring

Room roles, membership, state changes and result persistence are enforced by
the service. Scores are submitted by Android clients and persisted as reported;
the current game does not implement server-side replay verification or
anti-cheat validation. Do not treat the leaderboard as fraud-proof.
