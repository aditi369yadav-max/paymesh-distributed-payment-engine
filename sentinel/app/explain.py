"""Turns alerts into likely causes, a summary and answers. Fixed rules, so it can never invent a number."""
import re

from .detectors import Alert


def hypotheses(alerts: list[Alert], errors: list[dict]) -> list[dict]:
    """Each is a lead for a person to check, and names the alerts it rests on."""
    by_kind: dict[str, list[Alert]] = {}
    for alert in alerts:
        by_kind.setdefault(alert.kind, []).append(alert)

    def ids(*kinds):
        return [a.id for k in kinds for a in by_kind.get(k, [])]

    found = []

    def add(text, *kinds):
        found.append({"text": text, "evidence": ids(*kinds)})

    if "database" in by_kind:
        add("The database is probably down or unreachable. Payments cannot be accepted, and readings that "
            "come from the database may be missing or stale.", "database")
    if "app_down" in by_kind:
        add("The application is down or still starting; other readings may be stale.", "app_down")
    troubled = sorted({a.subject for k in ("bank_unhealthy", "circuit_open", "bank_errors")
                       for a in by_kind.get(k, [])})
    if troubled:
        add(f"Likely a problem at bank {', '.join(troubled)}. Payments can only go to banks that are still healthy, if any are.",
            "bank_unhealthy", "circuit_open", "bank_errors")
    slow_banks = [a for a in by_kind.get("latency_spike", []) if a.subject != "api"]
    if "payment_backlog" in by_kind:
        if slow_banks or troubled:
            add("The queue is probably growing because bank calls are slow or failing.",
                "payment_backlog", "latency_spike", "bank_errors")
        else:
            add("Payments are probably arriving faster than they can be executed.", "payment_backlog")
    if "unknown_backlog" in by_kind:
        add("Banks are not answering clearly. The money stays on hold until each outcome is confirmed.",
            "unknown_backlog", "bank_errors")
    if "outbox_backlog" in by_kind:
        add("Kafka is probably unreachable or slow. Payments are unaffected; events wait in the database.",
            "outbox_backlog", "kafka_unreachable")
    if "consumer_lag" in by_kind and "outbox_backlog" not in by_kind:
        add("The notification service is probably stopped or slow. Payments are unaffected.", "consumer_lag")
    if "reconciliation" in by_kind:
        add("Review the latest reconciliation report. Restarting the simulated banks also causes mismatches, "
            "because they forget their charges.", "reconciliation")
    return found


def summary(alerts: list[Alert], causes: list[dict], errors: list[dict], blind: list[str]) -> str:
    lines = []
    if blind:
        lines.append(f"Warning: {len(blind)} checks could not run, so this picture is incomplete.")
    if not alerts:
        lines.append("No alerts from the checks that ran." if blind else "No alerts.")
    else:
        lines.append(f"{len(alerts)} alert(s):")
        lines += [f"- [{a.id}] {a.message}" + (" (advisory)" if a.advisory else "") for a in alerts]
    if causes:
        lines.append("Possible causes:")
        lines += [f"- {c['text']} (from {', '.join(c['evidence'])})" for c in causes]
    elif alerts:
        lines.append("Possible causes: insufficient evidence.")
    serious = [e for e in errors if e["level"] == "ERROR"]
    if serious:
        lines.append("Errors logged in the last 15 minutes:")
        lines += [f"- {e['count']} x {e['logger']}: {e['message']}" for e in serious[:3]]
    return "\n".join(lines)


# A question can only select one of these. Nothing typed by anyone is ever run as a query.
INTENTS = {
    "database": (r"database|mysql|\bdb\b", ("database",)),
    "banks": (r"bank|provider|circuit|rout", ("bank_unhealthy", "circuit_open", "bank_errors", "latency_spike")),
    "latency": (r"slow|latenc|speed|fast", ("latency_spike",)),
    "kafka": (r"kafka|event|consumer|lag|notif|outbox",
              ("outbox_backlog", "consumer_lag", "kafka_unreachable")),
    "queue": (r"queue|backlog|pending|stuck|waiting|unknown|hold", ("payment_backlog", "unknown_backlog")),
    "reconciliation": (r"reconcil|mismatch|ledger|settle", ("reconciliation",)),
    "errors": (r"error|log|exception|crash", ()),
    "overview": (r"wrong|status|health|happen|incident|summary|ok\b|fine|problem", None),
}


def classify(question: str) -> str:
    text = question.lower()
    for intent, (pattern, _) in INTENTS.items():
        if re.search(pattern, text):
            return intent
    return "unsupported"


def answer(intent: str, report: dict) -> str:
    if intent == "unsupported":
        return ("I can only answer about: the database, banks, latency, the payment queue, Kafka, reconciliation, "
                "errors and the overall status. I cannot make or change payments.")
    if intent == "overview":
        return report["summary"]
    if intent == "errors":
        if report["logs"] is None:
            return "I cannot read the application log, so I cannot say whether there were errors."
        if not report["logs"]:
            return "No errors or warnings in the application log in the last 15 minutes."
        return "\n".join(f"{e['count']} x {e['level']} {e['logger']}: {e['message']}" for e in report["logs"][:5])
    wanted = INTENTS[intent][1]
    matching = [a for a in report["alerts"] if a["kind"] in wanted]
    if not matching:
        if report["blind"]:
            return "No related alerts, but some checks could not run, so I cannot say it is fine."
        return f"No alerts about {intent}."
    ids = {a["id"] for a in matching}
    lines = [f"[{a['id']}] {a['message']}" for a in matching]
    lines += [f"Possible cause: {c['text']}" for c in report["hypotheses"] if ids & set(c["evidence"])]
    return "\n".join(lines)
