"""Load test for a local PayMesh. Run it through load/run.py, which writes the report. Fake money only."""
import datetime
import json
import os
import pathlib
import platform
import random
import subprocess
import uuid

import gevent
import requests
from locust import FastHttpUser, between, events, task

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCENARIO = os.environ.get("PAYMESH_SCENARIO", "normal")
CUSTOMERS, MERCHANTS, AMOUNT = 50, 10, 100
DRAIN_LIMIT = 600

WORLD = {"customers": [], "merchants": [], "admin": None, "settled": 0.0, "keys": set(), "started": None}

# each query counts broken rows; every one must be 0
INVARIANTS = {
    "unbalanced journals":
        "SELECT COUNT(*) FROM (SELECT ledger_transaction_id FROM ledger_entries GROUP BY ledger_transaction_id "
        "HAVING SUM(IF(side = 'DEBIT', amount_minor, -amount_minor)) <> 0) x",
    "payments posted twice":
        "SELECT COUNT(*) FROM (SELECT reference_id FROM ledger_transactions WHERE reference_type = 'PAYMENT' "
        "GROUP BY reference_id, kind HAVING COUNT(*) > 1) x",
    "balances that differ from the ledger":
        "SELECT COUNT(*) FROM account_balances b JOIN accounts a ON a.id = b.account_id WHERE b.posted_minor <> "
        "(SELECT COALESCE(SUM(IF(e.side = a.normal_side, e.amount_minor, -e.amount_minor)), 0) "
        "FROM ledger_entries e WHERE e.account_id = a.id)",
    "holds without a payment":
        "SELECT COUNT(*) FROM account_balances b WHERE b.held_minor <> (SELECT COALESCE(SUM(p.amount_minor), 0) "
        "FROM payment_transactions p WHERE p.payer_account_id = b.account_id AND p.hold_active)",
}


def api(method, host, path, token=None, **kwargs):
    headers = {"Authorization": "Bearer " + token} if token else {}
    response = requests.request(method, host + path, headers=headers, timeout=30, **kwargs)
    if response.status_code >= 300:
        raise RuntimeError(f"{method} {path} answered {response.status_code}: {response.text[:200]}")
    return response


def metric(host, name):
    text = api("GET", host, "/actuator/prometheus").text
    return sum(float(line.rsplit(" ", 1)[1]) for line in text.splitlines()
               if line.startswith(name) and line[len(name):][:1] in ("{", " "))


TIMERS = {"one pick of the queue": "paymesh_execution_claim_seconds",
          "one execution step": "paymesh_execution_step_seconds",
          "one bank call": "paymesh_provider_calls_seconds"}


def picked(host):
    return (metric(host, "paymesh_execution_claim_size_sum"), metric(host, "paymesh_execution_claim_size_count"))


def timers(host):
    return {label: (metric(host, name + "_sum"), metric(host, name + "_count")) for label, name in TIMERS.items()}


def sql(query):
    done = subprocess.run(
        ["docker", "compose", "exec", "-T", "mysql", "sh", "-c",
         'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -u "$MYSQL_USER" "$MYSQL_DATABASE"'],
        cwd=ROOT, input=query + ";", capture_output=True, text=True, check=True)
    return done.stdout.split()


def output(*command):
    try:
        return subprocess.run(command, cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def wait_for_empty_queue(host, limit):
    """Returns (seconds waited, payments still unfinished)."""
    began = datetime.datetime.now()
    while True:
        left = metric(host, "paymesh_payments_unfinished")
        waited = (datetime.datetime.now() - began).total_seconds()
        if left == 0 or waited > limit:
            return waited, int(left)
        gevent.sleep(1)


def login(host, email, password):
    return api("POST", host, "/api/v1/auth/login", json={"email": email, "password": password}).json()["accessToken"]


def wallet(host, kind):
    email, password = f"load-{uuid.uuid4().hex[:12]}@example.test", uuid.uuid4().hex
    api("POST", host, "/api/v1/auth/register", json={"email": email, "password": password, "accountType": kind})
    token = login(host, email, password)
    return token, api("POST", host, "/api/v1/accounts", token, json={"currency": "INR"}).json()["accountId"]


def wait_until_ready(host, limit=180):
    print("Waiting for PayMesh to be ready...")
    began = datetime.datetime.now()
    while True:
        try:
            if requests.get(host + "/actuator/health", timeout=5).status_code == 200:
                return
        except requests.RequestException:
            pass
        if (datetime.datetime.now() - began).total_seconds() > limit:
            raise RuntimeError("the app did not become healthy: docker compose logs --tail 50 core")
        gevent.sleep(2)


@events.init.add_listener
def prepare(environment, **_):
    """Runs before Locust starts its clock, so setup does not eat into the measured time."""
    host = environment.host
    env = dict(line.split("=", 1) for line in (ROOT / ".env").read_text(encoding="utf-8-sig").splitlines()
               if "=" in line and not line.lstrip().startswith("#"))
    try:
        wait_until_ready(host)
        _, left = wait_for_empty_queue(host, DRAIN_LIMIT)
        if left:
            raise RuntimeError(f"{left} payments from earlier are still unfinished")
        admin = login(host, env.get("ADMIN_EMAIL", "").strip(), env.get("ADMIN_PASSWORD", "").strip())
        api("POST", host, "/api/v1/simulation/reset", admin)
        print(f"Creating {CUSTOMERS} customers and {MERCHANTS} merchants...")
        WORLD["merchants"] = [wallet(host, "MERCHANT")[1] for _ in range(MERCHANTS)]
        for _ in range(CUSTOMERS):
            token, account = wallet(host, "CUSTOMER")
            api("POST", host, f"/api/v1/simulation/accounts/{account}/fund", admin,
                json={"amountMinor": 100_000_000, "reference": "load-" + uuid.uuid4().hex})
            WORLD["customers"].append((token, account))
        if SCENARIO == "bank-down":
            api("POST", host, "/api/v1/simulation/providers/ALPHA/failure?mode=DOWN", admin)
        WORLD["admin"] = admin
        WORLD["settled"] = metric(host, "paymesh_payments_settled_total")
        WORLD["timers"] = timers(host)
        WORLD["picked"] = picked(host)
    except Exception as error:
        print(f"Setup failed: {error}")
        if "429" in str(error):
            print("Raise the limits first: see load/README.md")
        raise SystemExit(1)


@events.test_start.add_listener
def clock(**_):
    WORLD["started"] = datetime.datetime.now()


class Payer(FastHttpUser):
    wait_time = between(0.5, 1.5)

    def on_start(self):
        self.token, self.account = random.choice(WORLD["customers"])
        self.last = None

    def post(self, key, body, name):
        with self.client.post("/api/v1/payments", json=body, name=name, catch_response=True,
                              headers={"Authorization": "Bearer " + self.token, "Idempotency-Key": key}) as r:
            if r.status_code in (200, 202):
                self.last = r.json()["paymentId"]
                WORLD["keys"].add(key)
            else:
                r.failure(f"HTTP {r.status_code}")

    @task(5)
    def pay(self):
        key = uuid.uuid4().hex
        body = {"payerAccountId": self.account, "payeeAccountId": random.choice(WORLD["merchants"]),
                "amountMinor": AMOUNT, "currency": "INR"}
        if SCENARIO == "duplicates":   # the same request twice at the same moment
            gevent.joinall([gevent.spawn(self.post, key, body, "create payment") for _ in range(2)])
        else:
            self.post(key, body, "create payment")

    @task(2)
    def look(self):
        if self.last:
            self.client.get(f"/api/v1/payments/{self.last}", name="read payment",
                            headers={"Authorization": "Bearer " + self.token})


@events.test_stop.add_listener
def report(environment, **_):
    if WORLD["started"] is None:
        return
    host = environment.host
    seconds = (datetime.datetime.now() - WORLD["started"]).total_seconds()
    done_during = metric(host, "paymesh_payments_settled_total") - WORLD["settled"]
    waiting = int(metric(host, "paymesh_payments_unfinished"))
    print(f"Load finished. {waiting} payments still waiting; letting the queue empty...")
    drain, left = wait_for_empty_queue(host, DRAIN_LIMIT)
    api("POST", host, "/api/v1/simulation/reset", WORLD["admin"])
    inside = []
    for label, (total, count) in timers(host).items():
        was_total, was_count = WORLD["timers"][label]
        if count > was_count:
            inside.append(f"{label} {(total - was_total) / (count - was_count) * 1000:.0f}")

    total, count = picked(host)
    per_pick = (total - WORLD["picked"][0]) / max(1.0, count - WORLD["picked"][1])

    mine = ",".join("'%s'" % account for _, account in WORLD["customers"])
    payments = f"FROM payment_transactions p JOIN accounts a ON a.id = p.payer_account_id WHERE a.public_id IN ({mine})"
    statuses = sql(f"SELECT p.status, COUNT(*) {payments} GROUP BY p.status")
    statuses = dict(zip(statuses[::2], map(int, statuses[1::2])))
    took = sorted(float(x) / 1e6 for x in sql(
        f"SELECT TIMESTAMPDIFF(MICROSECOND, p.created_at, p.updated_at) {payments} "
        "AND p.status IN ('SUCCESS', 'FAILED')"))
    broken = {name: int(sql(query)[0]) for name, query in INVARIANTS.items()}
    created = sum(statuses.values())
    broken["payments that do not match a request key"] = abs(created - len(WORLD["keys"]))

    post = environment.stats.get("create payment", "POST")
    docker = output("docker", "info", "--format", "{{.NCPU}} CPUs, {{.MemTotal}} bytes of memory")
    lines = [
        f"## {SCENARIO}, {environment.runner.target_user_count} users, {seconds:.0f}s "
        f"({WORLD['started']:%Y-%m-%d %H:%M})", "",
        f"- commit {output('git', 'rev-parse', '--short', 'HEAD')}; {platform.system()}, "
        f"{os.cpu_count()} logical CPUs; Docker has {docker}; load generator on the same machine",
        f"- create requests: {post.num_requests}, {post.num_requests / seconds:.1f}/s, "
        f"{post.num_failures} errors",
        f"- time to accept (ms): p50 {post.get_response_time_percentile(0.5):.0f}, "
        f"p95 {post.get_response_time_percentile(0.95):.0f}, p99 {post.get_response_time_percentile(0.99):.0f}",
        f"- payments finished during the load: {done_during:.0f}, {done_during / seconds:.1f}/s",
        f"- still waiting when the load stopped: {waiting}; queue emptied in {drain:.0f}s"
        + (f", {left} NOT finished after {DRAIN_LIMIT}s" if left else ""),
        "- payments: " + ", ".join(f"{n} {s}" for s, n in sorted(statuses.items())),
    ]
    if took:
        lines.append("- time from accepted to finished (s): p50 %.1f, p95 %.1f, p99 %.1f"
                     % tuple(took[min(len(took) - 1, int(len(took) * q))] for q in (0.5, 0.95, 0.99)))
    if inside:
        lines.append("- inside the app, average ms: " + ", ".join(inside) + f"; payments per pick: {per_pick:.1f}")
    bad = {name: n for name, n in broken.items() if n}
    lines.append("- money checks: all passed" if not bad else f"- **money checks FAILED**: {json.dumps(bad)}")

    text = "\n".join(lines) + "\n\n"
    print("\n" + text)
    results = ROOT / "docs" / "load-results.md"
    if not results.exists():
        results.write_text("# Load test results\n\nWritten by `load/run.py`, exactly as measured. A laptop's "
                           "numbers describe that laptop, not production. Per-user rate limits were raised.\n\n",
                           encoding="utf-8")
    with results.open("a", encoding="utf-8") as out:
        out.write(text)
    if bad:
        environment.process_exit_code = 1
