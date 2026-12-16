"""Best-effort HTTPS room registration client used by the Windows host."""
from __future__ import annotations

import json
import os
import urllib.error
import urllib.request
from typing import Any

DEFAULT_DIRECTORY_URL = "https://rhythmgame-matchmaking.onrender.com"


class DirectoryClient:
    def __init__(self, base_url: str | None = None) -> None:
        self.base_url = (base_url or os.environ.get("RHYTHMGAME_DIRECTORY_URL", DEFAULT_DIRECTORY_URL)).rstrip("/")

    def publish(self, room: dict[str, Any], token: str) -> None:
        request = urllib.request.Request(
            self.base_url + "/v1/rooms",
            data=json.dumps({**room, "host_token": token}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        self._request(request)

    def update(self, room_code: str, room: dict[str, Any], token: str) -> None:
        request = urllib.request.Request(
            self.base_url + "/v1/rooms/" + room_code,
            data=json.dumps(room).encode("utf-8"),
            headers={"Content-Type": "application/json", "Authorization": "Bearer " + token},
            method="PUT",
        )
        self._request(request)

    def remove(self, room_code: str, token: str) -> None:
        request = urllib.request.Request(
            self.base_url + "/v1/rooms/" + room_code,
            headers={"Authorization": "Bearer " + token},
            method="DELETE",
        )
        self._request(request)

    @staticmethod
    def _request(request: urllib.request.Request) -> dict[str, Any]:
        with urllib.request.urlopen(request, timeout=5) as response:
            payload = json.loads(response.read(64_000).decode("utf-8"))
            if not isinstance(payload, dict):
                raise ValueError("Invalid directory response")
            return payload
