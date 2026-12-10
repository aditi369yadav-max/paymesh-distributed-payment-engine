"""PayMesh Sentinel. Read-only: it holds no PayMesh credential and offers no operation that changes anything."""
import os
from datetime import datetime, timezone
from pathlib import Path

from fastapi import FastAPI
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from . import detectors, explain
from .llm import Anthropic
from .sources import Prometheus, recent_errors, redact


def create_app(prom: Prometheus, log_file: str, llm=None) -> FastAPI:
    app = FastAPI(title="PayMesh Sentinel", description="Read-only operations assistant")

    def build() -> dict:
        try:
            logs, unread = recent_errors(log_file), []
        except OSError:
            logs, unread = None, ["application log: not readable"]
        alerts, blind = detectors.run_all(prom, logs)
        blind += unread
        causes = explain.hypotheses(alerts, logs or [])
        if any(a.severity == "critical" for a in alerts):
            status = "critical"
        elif any(a.severity == "warning" for a in alerts):
            status = "attention"
        else:
            status = "unknown" if blind else "ok"
        return {
            "generatedAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "status": status,
            "alerts": [a.as_dict() for a in alerts],
            "hypotheses": causes,
            "logs": logs,
            "blind": blind,
            "summary": explain.summary(alerts, causes, logs or [], blind),
        }

    def evidence(report: dict) -> dict[str, str]:
        items = {a["id"]: a["message"] for a in report["alerts"]}
        for number, entry in enumerate((report["logs"] or [])[:5], 1):
            items[f"E{number}"] = f"{entry['count']} x {entry['level']} {entry['logger']}: {entry['message']}"
        return items

    def reworded(question: str, report: dict) -> str | None:
        items = evidence(report)
        return llm.explain(redact(question), items) if llm and items else None

    @app.get("/health")
    def health():
        return {"status": "UP", "llm": llm is not None}

    @app.get("/report")
    def report(explained: bool = False):
        result = build()
        result["explanation"] = reworded("Summarise what is wrong and why.", result) if explained else None
        return result

    class Question(BaseModel):
        question: str = Field(min_length=1, max_length=300)

    @app.post("/ask")   # POST only to carry the question; it changes nothing
    def ask(body: Question):
        result = build()
        intent = explain.classify(body.question)
        explanation = reworded(body.question, result) if intent != "unsupported" else None
        return {"intent": intent, "answer": explain.answer(intent, result), "explanation": explanation,
                "status": result["status"], "generatedAt": result["generatedAt"]}

    @app.get("/", include_in_schema=False)
    def page():
        return FileResponse(Path(__file__).parent / "static" / "index.html")

    return app


def from_environment() -> FastAPI:
    key = os.environ.get("ANTHROPIC_API_KEY", "").strip()
    llm = Anthropic(key, os.environ.get("SENTINEL_LLM_MODEL") or "claude-haiku-5-5") if key else None
    return create_app(Prometheus(os.environ.get("PROMETHEUS_URL", "http://localhost:9090")),
                      os.environ.get("CORE_LOG_FILE", "/logs/core.log"), llm)
