"""Configuration and chart lookup for the YouTube song library."""

from __future__ import annotations

from dataclasses import dataclass
import json
import math
from pathlib import Path
import re
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, quote, urlencode, urlparse
from urllib.request import Request, urlopen


VIDEO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")
INVALID_FILENAME_RE = re.compile(r'[<>:"/\\|?*\x00-\x1f]')


class PlaylistConfigError(ValueError):
    """Raised when a YouTube playlist line is malformed."""


@dataclass
class PlaylistEntry:
    video_id: str
    url: str
    title_override: str | None = None
    start_seconds: float = 0.0
    resolved_title: str | None = None

    @property
    def title(self) -> str | None:
        return self.title_override or self.resolved_title

    @property
    def display_title(self) -> str:
        return self.title or f"YouTube video ({self.video_id})"


def youtube_video_id(url: str) -> str:
    """Extract an 11-character ID from supported YouTube watch/share URLs."""
    parsed = urlparse(url.strip())
    host = (parsed.hostname or "").lower()
    allowed = {
        "youtu.be", "www.youtu.be", "youtube.com", "www.youtube.com",
        "m.youtube.com", "music.youtube.com", "youtube-nocookie.com",
        "www.youtube-nocookie.com",
    }
    if host not in allowed:
        raise ValueError("Only youtube.com and youtu.be links are supported.")

    candidate = ""
    if host.endswith("youtu.be"):
        candidate = parsed.path.strip("/").split("/")[0]
    elif parsed.path.rstrip("/") == "/watch":
        candidate = parse_qs(parsed.query).get("v", [""])[0]
    else:
        parts = [part for part in parsed.path.split("/") if part]
        if len(parts) >= 2 and parts[0] in {"embed", "shorts", "live", "v"}:
            candidate = parts[1]

    if not VIDEO_ID_RE.fullmatch(candidate):
        raise ValueError("The link does not contain a valid YouTube video ID.")
    return candidate


def parse_playlist_text(contents: str) -> list[PlaylistEntry]:
    """Read one URL per line, with optional title and start-time overrides.

    Supported forms:
        VIDEO_URL
        VIDEO_URL | START_SECONDS
        TITLE | VIDEO_URL
        TITLE | VIDEO_URL | START_SECONDS
    """
    entries: list[PlaylistEntry] = []
    seen: set[str] = set()
    for line_number, raw in enumerate(contents.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue

        parts = [part.strip() for part in line.split("|")]
        title: str | None = None
        start_seconds = 0.0

        try:
            if len(parts) == 1:
                url = parts[0]
            elif len(parts) == 2:
                try:
                    youtube_video_id(parts[0])
                    url = parts[0]
                    start_seconds = float(parts[1])
                except ValueError:
                    title, url = parts
            elif len(parts) == 3:
                title, url, raw_start = parts
                start_seconds = float(raw_start)
            else:
                raise ValueError("Use one, two, or three fields separated by |.")

            video_id = youtube_video_id(url)
            if not math.isfinite(start_seconds) or start_seconds < 0:
                raise ValueError("Start time must be a non-negative number of seconds.")
            if title is not None and not title.strip():
                title = None
            if video_id not in seen:
                entries.append(PlaylistEntry(
                    video_id=video_id,
                    url=url,
                    title_override=title.strip() if title else None,
                    start_seconds=start_seconds,
                ))
                seen.add(video_id)
        except (TypeError, ValueError) as exc:
            raise PlaylistConfigError(f"Line {line_number}: {exc}") from exc

    return entries


def load_playlist(path: str | Path) -> list[PlaylistEntry]:
    """Load a UTF-8 playlist. A missing or empty file means an empty library."""
    source = Path(path)
    try:
        contents = source.read_text(encoding="utf-8-sig")
    except FileNotFoundError:
        return []
    except OSError as exc:
        raise PlaylistConfigError(f"Could not read {source.name}: {exc}") from exc
    return parse_playlist_text(contents)


def resolve_video_title(entry: PlaylistEntry, timeout: float = 5.0) -> str:
    """Resolve the public YouTube title using YouTube's oEmbed metadata endpoint."""
    if entry.title_override:
        return entry.title_override
    if entry.resolved_title:
        return entry.resolved_title

    query = urlencode({"url": entry.url, "format": "json"})
    request = Request(
        f"https://www.youtube.com/oembed?{query}",
        headers={"User-Agent": "RhythmGame/1.0"},
    )
    try:
        with urlopen(request, timeout=timeout) as response:
            payload = json.loads(response.read().decode("utf-8"))
        title = payload.get("title") if isinstance(payload, dict) else None
        if isinstance(title, str) and title.strip():
            entry.resolved_title = title.strip()
            return entry.resolved_title
    except (HTTPError, URLError, TimeoutError, OSError, ValueError, json.JSONDecodeError):
        pass

    # The ID keeps the item selectable while offline or when metadata is unavailable.
    return f"YouTube video ({entry.video_id})"


def safe_chart_stem(title: str) -> str:
    """Convert a YouTube title into a Windows-safe filename stem."""
    stem = INVALID_FILENAME_RE.sub("", title)
    stem = re.sub(r"\s+", " ", stem).strip().rstrip(". ")
    if not stem:
        stem = "YouTube video"
    # Keep filenames comfortably below common Windows path-length limits.
    return stem[:160].rstrip(". ")


def find_chart_for_title(directory: str | Path, title: str) -> Path:
    """Find the pre-generated chart named after the YouTube video's title.

    Both Title.chart.json (the generator's standard name) and Title.json are
    accepted. The files live beside the game executable or source launcher.
    """
    folder = Path(directory)
    stem = safe_chart_stem(title)
    candidates = (
        folder / f"{stem}.chart.json",
        folder / f"{stem}.json",
    )
    for candidate in candidates:
        if candidate.is_file():
            return candidate

    expected = " or ".join(f'"{candidate.name}"' for candidate in candidates)
    raise FileNotFoundError(
        f"No chart was found for YouTube title '{title}'. "
        f"Place {expected} in the RhythmGame folder."
    )
