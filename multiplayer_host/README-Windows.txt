# RhythmGame multiplayer host (Windows)

This program runs the player-hosted room coordinator on your Windows PC. It
does not need a dedicated online service or central game server.

## Start the host

1. Download and extract the RhythmGame Multiplayer Host for Windows bundle.
2. Double-click Start-RhythmGame-Multiplayer-Host.bat.
3. Approve the Windows Defender Firewall prompt for Private networks.
4. Keep the console window open while players are in your room.
5. In the Android app open MULTIPLAYER → CREATE ROOM on one phone.
6. Share the six-digit room code shown in that phone's lobby.
7. Other players choose JOIN ROOM, enter the Windows PC's LAN IP address,
   port 8765, and the room code.

All phones should be on the same Wi-Fi/LAN for the simplest setup. The Windows
console prints addresses it can listen on. Use the PC's Wi-Fi/Ethernet IPv4
address, not 127.0.0.1, on the phones.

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

Direct hosting over the public internet is not automatic. The host must have a
publicly reachable address and forward TCP port 8765 from the router to the
Windows PC, and Windows Firewall must allow the port. CGNAT, carrier NAT, and
restrictive networks may prevent port forwarding. This version does not
include a TURN relay or NAT traversal service.

The protocol is unencrypted and intended for a trusted private LAN. Do not
expose the port to untrusted networks or the public internet. Internet-ready
hosting should add authenticated TLS or a relay before public use.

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
