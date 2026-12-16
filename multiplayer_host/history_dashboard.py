"""Loopback-only browser dashboard for the Windows host's saved match history."""
from __future__ import annotations

import html
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from typing import Any

from history import HistoryStore


def start_dashboard(store: HistoryStore, port: int = 8767) -> ThreadingHTTPServer:
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt: str, *args: Any) -> None:
            pass

        def do_GET(self) -> None:
            if self.path == "/api/matches":
                body = json.dumps(store.recent_matches(200), ensure_ascii=False).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            matches = store.recent_matches(100)
            rows = []
            for match in matches:
                results = match["results"]
                player_rows = "".join(
                    "<tr><td>" + html.escape(str(index + 1)) + "</td><td>" +
                    html.escape(str(result.get("player_name", "PLAYER"))) + "</td><td>" +
                    html.escape(str(result.get("score", 0))) + "</td><td>" +
                    html.escape(str(result.get("accuracy", 0))) + "%</td><td>" +
                    html.escape(str(result.get("max_combo", 0))) + "</td><td>" +
                    html.escape(str(result.get("hits", 0))) + "</td><td>" +
                    html.escape(str(result.get("misses", 0))) + "</td><td>" +
                    ("HOST" if result.get("is_host") else "GUEST") + "</td><td>" +
                    html.escape(str(result.get("grade", ""))) + "</td></tr>"
                    for index, result in enumerate(results)
                )
                rows.append(
                    "<section><h2>" + html.escape(match["song_title"]) + "</h2><p>" +
                    html.escape(match["played_at"]) + " · " +
                    html.escape(match["difficulty"]) + " · Room " +
                    html.escape(match["room_code"]) + "</p><table><tr><th>#</th><th>Player</th>"
                    "<th>Score</th><th>Accuracy</th><th>Max combo</th><th>Hits</th><th>Misses</th>"
                    "<th>Role</th><th>Grade</th></tr>" +
                    player_rows + "</table></section>"
                )
            body_html = "".join(rows) or "<p>No completed matches have been recorded yet.</p>"
            page = ("<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' "
                    "content='width=device-width'><title>RhythmGame Match History</title>"
                    "<style>body{font:15px system-ui;background:#100a28;color:#f0ecff;"
                    "max-width:1000px;margin:32px auto;padding:0 16px}section{background:#21183c;"
                    "padding:18px;border-radius:12px;margin:16px 0}table{width:100%;border-collapse:collapse}"
                    "td,th{text-align:left;padding:8px;border-bottom:1px solid #51456d}"
                    "p{color:#b9b0cf;font-size:13px}</style></head><body><h1>RhythmGame Match History</h1>"
                    "<p>Saved locally on this Windows host. Latest 100 matches.</p>" +
                    body_html + "</body></html>").encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(page)))
            self.end_headers()
            self.wfile.write(page)

    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    Thread(target=server.serve_forever, name="RhythmGame-History-Dashboard", daemon=True).start()
    return server
