@echo off
cd /d "%~dp0"
RhythmGameMultiplayerHost.exe --port 8765
if errorlevel 1 (
  echo.
  echo The multiplayer host stopped with an error.
  pause
)
