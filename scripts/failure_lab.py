#!/usr/bin/env python3
"""Break a running PayMesh on purpose, then check that no money was lost, invented or taken twice.

    python scripts/failure_lab.py            all experiments
    python scripts/failure_lab.py redis      only the ones named

Needs Python 3 and Docker. The app must be running with SIMULATION_ENABLED=true. It stops and
starts this project's containers, and puts them back afterwards. Everything is fake money.
Results are written to docs/failure-lab-results.md exactly as observed.
"""
import collections
import concurrent.futures
import datetime
import json
import pathlib
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

ROOT = pathlib.Path(__file__).resolve().parent.parent
APP = "http://127.0.0.1:8080"   # not "localhost": Windows tries ::1 first and stalls
AMOUNT = 12500
BANKS = ("ALPHA", "BETA", "GAMMA")
DONE = ("SUCCESS", "FAILED")
STOPPED = set()


class Broken(Exception):
    """The experiment cannot continue."""


# ---- talking to the app and to Docker ----------------------------------------------------------

def request(method, path, token=None, body=None, key=None):
    """Returns (status, body). Status 0 means no answer at all."""
    req = urllib.request.Request(APP + path, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    if key:
        req.add_header("Idempotency-Key", key)
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(req, data, timeout=20) as response:
            status, raw = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, raw = error.code, error.read()
    except OSError:
        return 0, None
    try:
        return status, json.loads(raw) if raw else None
    except ValueError:
        return status, raw.decode(errors="replace")


def ok(method, path, token=None, body=None, key=None):
    for _ in range(8):
        status, answer = request(method, path, token, body, key)
        if status != 429:
            break
        print("   (rate limited, waiting)")
        time.sleep(15)
    if not 200 <= status < 300:
        raise Broken(f"{method} {path} answered {status}: {answer}")
    return answer


def compose(*args, stdin=None):
    done = subprocess.run(["docker", "compose", *args], cwd=ROOT, input=stdin, capture_output=True, text=True)
    if done.returncode != 0:
        raise Broken(f"docker compose {' '.join(args)} failed: {done.stderr.strip()}")
    return done.stdout


def stop(service, how="stop"):
    STOPPED.add(service)
    compose(how, service)


def start(service):
    compose("start", service)
    STOPPED.discard(service)


def wait_for(what, check, seconds=180, every=1.0):
    deadline = time.time() + seconds
    while True:
        value = check()
        if value:
            return value
        if time.time() > deadline:
            raise Broken(f"gave up after {seconds}s waiting for {what}")
        time.sleep(every)


def wait_until_up():
    wait_for("the app to be healthy", lambda: request("GET", "/actuator/health")[0] == 200)


def metric(name):
    status, text = request("GET", "/actuator/prometheus")
    if status != 200:
        raise Broken(f"metrics answered {status}")
    return sum(float(line.rsplit(" ", 1)[1]) for line in text.splitlines()
               if line.startswith(name) and line[len(name):][:1] in ("{", " "))


def notifications(ids):
    """How many notifications each payment has, read straight from the database."""
    wanted = ",".join("'%s'" % i for i in ids if i.replace("-", "").replace("_", "").isalnum())
    out = compose("exec", "-T", "mysql", "sh", "-c",
                  'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -u "$MYSQL_USER" "$MYSQL_DATABASE"',
                  stdin=f"SELECT payment_id, COUNT(*) FROM notifications WHERE payment_id IN ({wanted}) "
                        "GROUP BY payment_id;")
    return {line.split("\t")[0]: int(line.split("\t")[1]) for line in out.splitlines() if "\t" in line}


def settings():
    env = ROOT / ".env"
    if not env.exists():
        sys.exit("No .env file found next to docker-compose.yml")
    pairs = (line.split("=", 1) for line in env.read_text(encoding="utf-8-sig").splitlines()
             if "=" in line and not line.lstrip().startswith("#"))
    return {key.strip(): value.strip() for key, value in pairs}


# ---- one customer and one merchant per experiment ----------------------------------------------

class World:
    def __init__(self, affordable=20):
        config = settings()
        self.admin = ok("POST", "/api/v1/auth/login", body={
            "email": config.get("ADMIN_EMAIL", ""), "password": config.get("ADMIN_PASSWORD", "")})["accessToken"]
        ok("POST", "/api/v1/simulation/reset", self.admin)
        self.customer, self.payer = self._wallet("CUSTOMER")
        self.merchant, self.payee = self._wallet("MERCHANT")
        self.funded = affordable * AMOUNT
        ok("POST", f"/api/v1/simulation/accounts/{self.payer}/fund", self.admin,
           {"amountMinor": self.funded, "reference": "lab-" + uuid.uuid4().hex})
        self.notes = []
        self.failures = []

    def _wallet(self, kind):
        login = {"email": f"{kind.lower()}-{uuid.uuid4().hex[:8]}@example.test", "password": uuid.uuid4().hex}
        ok("POST", "/api/v1/auth/register", body={**login, "accountType": kind})
        token = ok("POST", "/api/v1/auth/login", body=login)["accessToken"]
        return token, ok("POST", "/api/v1/accounts", token, {"currency": "INR"})["accountId"]

    def note(self, text):
        print("   " + text)
        self.notes.append(text)

    def expect(self, condition, text):
        print(("   PASS  " if condition else "   FAIL  ") + text)
        self.notes.append(("PASS: " if condition else "**FAIL**: ") + text)
        if not condition:
            self.failures.append(text)

    def pay(self, key=None):
        order = {"payerAccountId": self.payer, "payeeAccountId": self.payee,
                 "amountMinor": AMOUNT, "currency": "INR"}
        return request("POST", "/api/v1/payments", self.customer, order, key or uuid.uuid4().hex)

    def pay_many(self, count):
        answers = [self.pay() for _ in range(count)]
        accepted = [a for s, a in answers if s == 202]
        if len(accepted) != count:
            raise Broken(f"only {len(accepted)} of {count} payments accepted: {[s for s, _ in answers]}")
        return accepted

    def payments(self):
        return ok("GET", "/api/v1/payments?limit=100", self.customer)["items"]

    def balance(self, token, account):
        return ok("GET", f"/api/v1/accounts/{account}/balance", token)

    def attempts(self):
        return [a for p in self.payments()
                for a in ok("GET", f"/api/v1/payments/{p['paymentId']}/attempts", self.admin)]

    def settle(self, seconds=180):
        began = time.time()
        wait_for("every payment to finish",
                 lambda: all(p["status"] in DONE for p in self.payments()), seconds)
        return time.time() - began

    def check_money(self):
        """The checks every experiment ends with."""
        payments = self.payments()
        states = collections.Counter(p["status"] for p in payments)
        won = states["SUCCESS"]
        self.note(f"{len(payments)} payments: " + ", ".join(f"{n} {s}" for s, n in sorted(states.items())))
        self.expect(set(states) <= set(DONE), "every payment reached SUCCESS or FAILED")
        mine, theirs = self.balance(self.customer, self.payer), self.balance(self.merchant, self.payee)
        self.expect(mine["heldMinor"] == 0, "no money left on hold")
        self.expect(mine["postedMinor"] == self.funded - won * AMOUNT and theirs["postedMinor"] == won * AMOUNT,
                    f"balances match {won} successful payments exactly")
        lines = ok("GET", f"/api/v1/ledger/accounts/{self.payer}?limit=100", self.customer)["items"]
        self.expect(len(lines) == 1 + won, "one ledger entry per successful payment, plus the funding")
        ok("POST", "/api/v1/simulation/reset", self.admin)   # compare with banks that are answering
        report = ok("POST", "/api/v1/reconciliation/run", self.admin)
        items = ok("GET", f"/api/v1/reconciliation/reports/{report['reportId']}", self.admin)["items"]
        ids = {p["paymentId"] for p in payments} | {self.payer, self.payee}
        serious = ("UNBALANCED_JOURNAL", "DUPLICATE_ENTRY", "BALANCE_DRIFT", "ORPHAN_HOLD")
        found = [i["findingType"] for i in items if i["resourceId"] in ids or i["findingType"] in serious]
        self.expect(not found and len(items) < 1000,
                    "reconciliation finds nothing wrong" + (f" (found {found})" if found else ""))


# ---- experiments -------------------------------------------------------------------------------

def duplicate(w):
    key = uuid.uuid4().hex
    with concurrent.futures.ThreadPoolExecutor(20) as pool:
        answers = list(pool.map(lambda _: w.pay(key), range(20)))
    w.note(f"20 identical requests at once, HTTP answers: {dict(collections.Counter(s for s, _ in answers))}")
    w.settle()
    w.expect(len(w.payments()) == 1, "exactly one payment was created")


def concurrency(w):
    with concurrent.futures.ThreadPoolExecutor(40) as pool:
        answers = list(pool.map(lambda _: w.pay(), range(40)))
    counts = dict(collections.Counter(s for s, _ in answers))
    w.note(f"40 payments at once from a wallet that can afford 10, HTTP answers: {counts}")
    took = w.settle()
    w.note(f"all accepted payments finished within {took:.0f}s")
    won = sum(p["status"] == "SUCCESS" for p in w.payments())
    short = sum(p.get("failureCode") == "INSUFFICIENT_FUNDS" for p in w.payments())
    w.note(f"recorded as FAILED for insufficient funds: {short}")
    w.expect(won <= 10, f"the wallet was not overspent ({won} succeeded)")


def banks_down(w):
    for bank in BANKS:
        ok("POST", f"/api/v1/simulation/providers/{bank}/failure?mode=DOWN", w.admin)
    w.pay_many(3)
    time.sleep(8)
    waiting = [p for p in w.payments() if p["status"] not in DONE]
    held = w.balance(w.customer, w.payer)["heldMinor"]
    w.note(f"all banks down for 8s: {len(waiting)} of 3 payments still waiting, Rs {held / 100:.0f} on hold")
    w.expect(len(waiting) == 3 and held == 3 * AMOUNT, "payments waited with the money held, not lost")
    ok("POST", "/api/v1/simulation/reset", w.admin)
    w.note(f"banks restored; all finished after {w.settle():.0f}s")


def banks_timeout(w):
    for bank in BANKS:
        ok("POST", f"/api/v1/simulation/providers/{bank}/failure?mode=TIMEOUT", w.admin)
    w.pay_many(3)
    w.note(f"banks charge but answer too late; all finished after {w.settle():.0f}s")
    attempts = w.attempts()
    unanswered = [a for a in attempts if a.get("errorCode") == "NO_ANSWER"]
    w.note(f"{len(unanswered)} charges got no answer and were settled by asking the bank")
    charged = collections.Counter(a["reference"].rsplit("-", 1)[0] for a in attempts if a["outcome"] == "SUCCESS")
    w.expect(all(n == 1 for n in charged.values()), "no payment was charged at two banks")


def core_crash(w):
    for bank in BANKS:
        ok("POST", f"/api/v1/simulation/providers/{bank}/failure?mode=TIMEOUT", w.admin)
    w.pay_many(5)
    def mid_flight():
        states = collections.Counter(p["status"] for p in w.payments())
        return states if states["PROCESSING"] else None

    seen = wait_for("a bank call to be in progress", mid_flight, 30, 0.1)
    stop("core", "kill")
    w.note(f"app killed while payments were: {dict(seen)}")
    start("core")
    wait_until_up()
    w.note(f"app restarted; all finished {w.settle(240):.0f}s after it was healthy")
    lost = sum(a.get("errorCode") == "WORKER_LOST" for a in w.attempts())
    w.note(f"attempts recovered after their worker died: {lost}")
    w.expect(lost >= 1, "the crash really did interrupt a payment, so recovery was exercised")
    w.expect(len(w.payments()) == 5, "all 5 payments survived the crash")


def redis(w):
    def average_ms():
        began = time.time()
        w.pay_many(5)
        return (time.time() - began) / 5 * 1000

    usual = average_ms()
    w.settle()
    before = metric("paymesh_ratelimit_fallback_total")
    stop("redis")
    without = average_ms()
    w.note(f"time to accept a payment, average of 5: {usual:.0f} ms with Redis, {without:.0f} ms without")
    w.settle()
    used = metric("paymesh_ratelimit_fallback_total") - before
    w.expect(used >= 5, f"the in-memory limiter took over ({used:.0f} times)")
    start("redis")


def kafka(w):
    stop("kafka")
    w.pay_many(5)
    w.note(f"Kafka stopped: all 5 payments still finished, after {w.settle():.0f}s")
    backlog = metric("paymesh_outbox_unpublished")
    w.expect(backlog > 0, f"events waited in the database ({backlog:.0f} unpublished)")
    start("kafka")
    began = time.time()
    wait_for("the backlog to be published", lambda: metric("paymesh_outbox_unpublished") == 0, 240)
    w.note(f"Kafka restarted: backlog published within {time.time() - began:.0f}s")
    check_notifications(w)


def consumer_crash(w):
    stop("notification-service", "kill")
    w.pay_many(5)
    w.settle()
    ids = [p["paymentId"] for p in w.payments()]
    w.expect(not notifications(ids), "payments finished with the notification service dead")
    start("notification-service")
    check_notifications(w)


def check_notifications(w):
    ids = [p["paymentId"] for p in w.payments()]
    began = time.time()
    wait_for("all notifications", lambda: len(notifications(ids)) == len(ids), 240, 3)
    w.note(f"notifications caught up in {time.time() - began:.0f}s")
    time.sleep(5)   # give any duplicate delivery time to show up
    w.expect(all(n == 1 for n in notifications(ids).values()), "exactly one notification per payment")


def database(w):
    keys = [uuid.uuid4().hex for _ in range(6)]
    before = [w.pay(k)[0] for k in keys[:3]]
    stop("mysql")
    during = [w.pay(k)[0] for k in keys[3:]]
    w.note(f"HTTP answers before the database stopped: {before}, while it was down: {during}")
    w.expect(all(s >= 500 or s == 0 for s in during), "no payment was accepted without a database")
    w.expect(all(s == 503 for s in during), "the refusal said 503, try again later")
    start("mysql")
    wait_until_up()
    after = [w.pay(k)[0] for k in keys]
    w.note(f"client resends all 6 requests with the same keys: {after}")
    w.settle(240)
    w.expect(len(w.payments()) == 6, "exactly 6 payments exist: nothing lost, nothing doubled")


EXPERIMENTS = {
    "duplicate": ("Duplicate requests", duplicate),
    "concurrency": ("High concurrency", concurrency),
    "banks-down": ("All banks down", banks_down),
    "banks-timeout": ("Banks answer too late", banks_timeout),
    "core-crash": ("Application killed mid-payment", core_crash),
    "redis": ("Redis down", redis),
    "kafka": ("Kafka down", kafka),
    "consumer-crash": ("Notification service killed", consumer_crash),
    "database": ("Database down", database),
}


def main():
    chosen = sys.argv[1:] or list(EXPERIMENTS)
    unknown = [c for c in chosen if c not in EXPERIMENTS]
    if unknown:
        sys.exit(f"Unknown: {unknown}. Choose from: {', '.join(EXPERIMENTS)}")
    if request("GET", "/actuator/health")[0] != 200:
        sys.exit("PayMesh is not running or not ready. Start it, wait a minute, and try again.")

    results = []
    for name in chosen:
        title, run = EXPERIMENTS[name]
        print(f"\n== {title} ==")
        world = None
        try:
            world = World(affordable=10 if name == "concurrency" else 20)
            run(world)
            world.check_money()
            results.append((title, not world.failures, world.notes))
        except Exception as error:   # record it and carry on with the next experiment
            print(f"   FAIL  could not finish: {error}")
            notes = world.notes if world else []
            results.append((title, False, notes + [f"**FAIL**: could not finish: {error}"]))
        finally:
            for service in list(STOPPED):
                start(service)
            wait_until_up()

    passed = sum(good for _, good, _ in results)
    lines = ["# Failure lab results", "",
             f"Written by `scripts/failure_lab.py` on {datetime.datetime.now():%Y-%m-%d %H:%M}. "
             f"{passed} of {len(results)} experiments passed. One run on one laptop with fake money.", ""]
    for title, good, notes in results:
        lines += [f"## {title}: {'passed' if good else 'FAILED'}", ""] + [f"- {n}" for n in notes] + [""]
    out = ROOT / "docs" / "failure-lab-results.md"
    if chosen == list(EXPERIMENTS):
        out.write_text("\n".join(lines), encoding="utf-8")
        print(f"\nResults saved to {out.relative_to(ROOT)}")
    print(f"\n{passed} of {len(results)} experiments passed")


if __name__ == "__main__":
    main()
