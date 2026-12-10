"""Alerts come from here, from fixed queries, thresholds and statistics. No language model is involved."""
import re
from dataclasses import asdict, dataclass
from statistics import median

from sklearn.ensemble import IsolationForest


@dataclass
class Alert:
    kind: str
    subject: str
    severity: str          # critical | warning | info
    message: str           # the evidence, with the numbers it rests on
    advisory: bool = False
    id: str = ""

    def as_dict(self) -> dict:
        return asdict(self)


BANK_P95 = ("histogram_quantile(0.95, sum by (le, provider) "
            "(rate(paymesh_provider_calls_seconds_bucket[2m])))")
API_P95 = ("histogram_quantile(0.95, sum by (le) "
           '(rate(http_server_requests_seconds_bucket{uri!~"/actuator.*"}[2m])))')


def robust_z(history: list[float], current: float) -> float:
    """Distance from the median in units of median absolute deviation: one old spike cannot hide a new one."""
    middle = median(history)
    spread = median(abs(x - middle) for x in history)
    spread = max(spread, 0.05 * abs(middle), 1e-3)   # a perfectly flat history must not make noise look huge
    return 0.6745 * (current - middle) / spread


def app_down(prom):
    states = {m.get("job"): v for m, v in prom.now("up")}
    if states.get("paymesh-core") != 1:
        yield Alert("app_down", "core", "critical", "Prometheus cannot scrape the payment application")
    if states.get("kafka") == 0:
        yield Alert("kafka_unreachable", "kafka", "warning", "Prometheus cannot read Kafka's metrics")


def banks(prom):
    for metric, value in prom.now("paymesh_provider_healthy"):
        if value == 0:
            name = metric["provider"]
            yield Alert("bank_unhealthy", name, "warning", f"Bank {name} is failing its health check")
    for metric, value in prom.now("paymesh_provider_circuit_open"):
        if value == 1:
            name = metric["provider"]
            yield Alert("circuit_open", name, "warning",
                        f"The circuit breaker for bank {name} is open, so it is not being called")
    total = {m["provider"]: v for m, v in prom.now(
        "sum by (provider) (increase(paymesh_provider_calls_seconds_count[5m]))")}
    bad = {m["provider"]: v for m, v in prom.now(
        'sum by (provider) (increase(paymesh_provider_calls_seconds_count{outcome!~"SUCCESS|DECLINED"}[5m]))')}
    for name, calls in total.items():
        failed = bad.get(name, 0)
        if calls >= 10 and failed / calls > 0.2:
            yield Alert("bank_errors", name, "warning",
                        f"Bank {name} gave no usable answer to {failed / calls:.0%} of about "
                        f"{calls:.0f} calls in 5 minutes")


def queues(prom):
    waiting = {m["status"]: v for m, v in prom.now("paymesh_payments_unfinished")}
    unknown = waiting.get("UNKNOWN", 0)
    if unknown >= 5:
        yield Alert("unknown_backlog", "payments", "warning",
                    f"{unknown:.0f} payments have an unknown outcome and still hold money")
    queued = waiting.get("PENDING", 0) + waiting.get("PROCESSING", 0)
    if queued >= 50:
        yield Alert("payment_backlog", "payments", "warning", f"{queued:.0f} payments are waiting to be executed")
    for _, value in prom.now("paymesh_outbox_unpublished"):
        if value >= 20:
            yield Alert("outbox_backlog", "events", "warning", f"{value:.0f} events are not yet published to Kafka")
    for metric, value in prom.now("sum by (consumergroup) (clamp_min(kafka_consumergroup_lag, 0))"):
        if value >= 20:
            group = metric["consumergroup"]
            yield Alert("consumer_lag", group, "warning", f"Consumer group {group} is {value:.0f} messages behind")
    for _, value in prom.now("paymesh_reconciliation_mismatches"):
        if value > 0:
            yield Alert("reconciliation", "ledger", "info",
                        f"The last reconciliation reported {value:.0f} mismatches")


def latency_spikes(prom):
    series = [(m["provider"], f"Bank {m['provider']}", v) for m, v in prom.over(BANK_P95)]
    series += [("api", "The payment API", v) for _, v in prom.over(API_P95)]
    for subject, label, values in series:
        if len(values) < 20:
            continue   # not enough history to say what is normal
        history, current = values[:-4], median(values[-4:])
        usual = median(history)
        if robust_z(history, current) > 3.5 and current - usual > 0.1:
            yield Alert("latency_spike", subject, "warning",
                        f"{label} is slow: 95th percentile {current * 1000:.0f} ms against a usual {usual * 1000:.0f} ms")


FEATURES = [
    "sum(rate(paymesh_payments_settled_total[2m]))",
    'sum(rate(paymesh_payments_settled_total{status="FAILED"}[2m]))',
    'sum(paymesh_payments_unfinished)',
    "sum(rate(paymesh_provider_calls_seconds_sum[2m]))",
]


def unusual_traffic(prom):
    """IsolationForest over recent traffic. Advisory only: unusual is not the same as wrong."""
    columns = []
    for query in FEATURES:
        result = prom.over(query)
        if not result:
            return
        columns.append(result[0][1])
    length = min(len(c) for c in columns)
    if length < 40:
        return
    rows = list(zip(*(c[-length:] for c in columns)))
    history, current = rows[:-4], rows[-1]
    if len(set(history)) < 5:
        return   # a system that was idle has no normal to compare with
    # the current point is included in the fit: a forest cannot tell how far outside its
    # training data a point lies, but it can see that one is isolated much sooner than the rest
    sample = history + [current]
    scores = IsolationForest(n_estimators=200, random_state=7).fit(sample).score_samples(sample)
    if scores[-1] < -0.6 and scores[-1] < min(scores[:-1]) - 0.03:
        yield Alert("unusual_traffic", "traffic", "info",
                    "Current traffic looks unlike anything in the past hour", advisory=True)


DATABASE_TROUBLE = re.compile(
    r"Communications link failure|Connection is not available|database unavailable|SQLState: 08")


def from_logs(errors: list[dict]):
    """Only what was logged in the last two minutes: older lines are history, not the current state."""
    database = sum(e["recent"] for e in errors if DATABASE_TROUBLE.search(e["message"]))
    if database:
        yield Alert("database", "mysql", "critical",
                    f"The application logged {database} database connection errors in the last 2 minutes")
        return   # the other errors are most likely the same fault seen from elsewhere
    other = sum(e["recent"] for e in errors if e["level"] == "ERROR")
    if other:
        yield Alert("errors_logged", "core", "warning",
                    f"The application logged {other} errors in the last 2 minutes")


DETECTORS = [app_down, banks, queues, latency_spikes, unusual_traffic]


def run_all(prom, errors: list[dict] | None = None) -> tuple[list[Alert], list[str]]:
    """Returns the alerts, and the checks that could not run. A check that cannot run is never a pass."""
    alerts, blind = list(from_logs(errors or [])), []
    for detector in DETECTORS:
        try:
            alerts.extend(list(detector(prom)))
        except Exception as error:   # one broken query must not hide the others
            blind.append(f"{detector.__name__}: {type(error).__name__}")
    order = {"critical": 0, "warning": 1, "info": 2}
    alerts.sort(key=lambda a: order[a.severity])
    for number, alert in enumerate(alerts, 1):
        alert.id = f"A{number}"
    return alerts, blind
