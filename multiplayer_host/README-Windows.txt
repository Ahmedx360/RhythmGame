# RhythmGame multiplayer host (Windows)

This program runs the player-hosted room coordinator on your Windows PC. It
does not need a dedicated online service or central game server.

## Start the host

1. Download and extract the RhythmGame Multiplayer Host for Windows bundle.
2. Double-click Start-RhythmGame-Multiplayer-Host.bat.
3. Approve the Windows Defender Firewall prompt for Private networks.
4. Keep the console window open while players are in your room.
5. In the Android app open MULTIPLAYER → CREATE ROOM on one phone.
6. Guests open MULTIPLAYER → FIND NEARBY ROOMS. The room should appear in
   their list; they tap it to join. No IP, port, or room-code typing is needed.
7. If discovery is blocked by the Wi-Fi/router, guests can still choose
   JOIN MANUALLY and enter the Windows PC address, TCP port 8765, and room code.

Nearby discovery uses UDP port 8766; actual gameplay coordination uses TCP
port 8765. Allow both ports through Windows Defender Firewall on Private
networks. All phones must be on the same Wi-Fi/LAN for automatic discovery.
Some guest Wi-Fi networks enable client isolation and block device discovery.

## Song compatibility

The selected track and chart must exist in each player's RhythmGame library.
YouTube tracks must be available in each player's playlist/library and
playable on that device. Local MP3 tracks must have the same filename and
matching chart on every player's device. Each Android app checks the selected
chart and reports READY before the host can start. The host server coordinates
the battle; it does not upload or redistribute media.

The server sends a ten-second start countdown after the host starts. Each
phone loads the selected track locally and starts playback at the countdown.
This first version targets casual LAN play; device playback and network
latency can still cause small timing differences.

## Playing over the internet

The Android app's FIND ONLINE ROOMS list uses the public matchmaking directory.
The directory stores temporary room listings only; the Windows PC remains the
actual game server and stores match history locally.

### One-time directory deployment

1. Open the repository's `render.yaml` deployment blueprint in Render and
   deploy the service named `rhythmgame-matchmaking` from this branch.
2. The app and Windows host are configured to use
   `https://rhythmgame-matchmaking.onrender.com` by default. If Render assigns
   a different URL, set `RHYTHMGAME_DIRECTORY_URL` on the Windows host and
   update `DIRECTORY_URL` in Android's `InternetRoomDiscovery.kt`, then rebuild.
3. Keep the directory service deployed. It only holds short-lived room
   advertisements and removes rooms when the host disconnects or stops sending
   heartbeats.

### Host network setup

1. Forward TCP port 8765 on the router to the Windows PC's local IPv4 address.
2. Allow inbound TCP port 8765 through Windows Defender Firewall.
3. The host PC must have a public IPv4 address reachable from the internet.
   CGNAT, carrier NAT, double NAT, and restrictive firewalls can prevent direct
   connections. This version does not include a traffic relay to bypass CGNAT.
4. Start the Windows host and create a room from the Android app. It registers
   itself in the public directory; guests anywhere can open FIND ONLINE ROOMS
   and tap the room to connect.

LAN discovery remains available on UDP port 8766. Internet room listings use
HTTPS, while gameplay currently connects directly to the host over TCP.

## Match history

The Windows host records each completed round in a local SQLite database:
`%APPDATA%\\RhythmGame\\multiplayer_history.sqlite3`. It stores the room,
song, difficulty, timestamp, player display names, submitted scores, accuracy,
combo, hits, misses, and grade. Open
`http://127.0.0.1:8767` on the host PC to view the latest match history, or
use `/api/matches` for JSON. The dashboard listens on loopback only and is not
exposed to the internet.

Scores are recorded as reported by each Android client; this is not a
server-side anti-cheat system. The current direct TCP game connection is not
end-to-end encrypted. Do not use public hosting with untrusted players until
transport security and stronger player authentication are added.

## Controls

- The first player to create the room becomes the room host.
- Only the room host can select a song, start a match, and return everyone
  from the result board to the room.
- Up to eight players can join.
- Everyone must have the selected song/chart and be marked READY before start.
- Results are ranked by total score, then accuracy, then max combo.
- The host server coordinates submitted results; it does not yet provide
  server-side anti-cheat verification.
- Press Ctrl+C in the Windows server console to stop hosting.
