"""The only two things Sentinel can read: Prometheus, and a read-only copy of the application log."""
import json
import re
import time
from datetime import datetime, timezone

import httpx

_SECRETS = [
    (re.compile(r"eyJ[\w-]+\.[\w-]+\.[\w-]+"), "<token>"),
    (re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+"), "<email>"),
    (re.compile(r"\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b", re.I), "<id>"),
    (re.compile(r"(?i)\b(password|secret|api[-_]?key|authorization)\b\s*[=:]\s*\S+"), r"\1=<redacted>"),
]


def redact(text: str) -> str:
    for pattern, replacement in _SECRETS:
        text = pattern.sub(replacement, text)
    return text


class Prometheus:
    def __init__(self, url: str, client: httpx.Client | None = None):
        self.url = url.rstrip("/")
        self.client = client or httpx.Client(timeout=5)

    def now(self, query: str) -> list[tuple[dict, float]]:
        data = self._get("/api/v1/query", {"query": query})
        return [(s["metric"], float(s["value"][1])) for s in data if s["value"][1] != "NaN"]

    def over(self, query: str, minutes: int = 60, step: int = 30) -> list[tuple[dict, list[float]]]:
        end = time.time()
        data = self._get("/api/v1/query_range",
                         {"query": query, "start": end - minutes * 60, "end": end, "step": step})
        return [(s["metric"], [float(v) for _, v in s["values"] if v != "NaN"]) for s in data]

    def _get(self, path: str, params: dict) -> list:
        response = self.client.get(self.url + path, params=params)
        response.raise_for_status()
        return response.json()["data"]["result"]


def recent_errors(path: str, minutes: int = 15, tail_bytes: int = 2_000_000, now_minutes: int = 2) -> list[dict]:
    """ERROR and WARN lines from the last few minutes, grouped and redacted. Raises OSError if unreadable."""
    with open(path, "rb") as log:
        log.seek(0, 2)
        size = log.tell()
        log.seek(max(0, size - tail_bytes))
        lines = log.read().decode("utf-8", errors="replace").splitlines()

    since = time.time() - minutes * 60
    fresh = time.time() - now_minutes * 60
    groups: dict[tuple, dict] = {}
    for line in lines:
        try:
            entry = json.loads(line)
            log_fields = entry.get("log") or {}
            level = log_fields.get("level") or entry["log.level"]
            if level not in ("ERROR", "WARN"):
                continue
            stamp = re.sub(r"(\.\d{6})\d+", r"\1", entry["@timestamp"]).replace("Z", "+00:00")
            logged = datetime.fromisoformat(stamp).astimezone(timezone.utc).timestamp()
            if logged < since:
                continue
            logger = (log_fields.get("logger") or entry.get("log.logger", "?")).rsplit(".", 1)[-1]
            message = redact(str(entry.get("message", "")))[:200]
        except (ValueError, KeyError, TypeError):
            continue   # a half-written or foreign line
        key = (level, logger, re.sub(r"\d+", "#", message))
        group = groups.setdefault(key, {"level": level, "logger": logger, "message": message,
                                        "count": 0, "recent": 0})
        group["count"] += 1
        group["recent"] += logged >= fresh
    return sorted(groups.values(), key=lambda g: (g["level"] != "ERROR", -g["count"]))
