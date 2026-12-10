#!/usr/bin/env python3
"""Walk a running PayMesh through a normal payment, a duplicate, a bank outage and a timeout.

Needs only Python 3. Reads ADMIN_EMAIL and ADMIN_PASSWORD from .env, and the app must be running
with SIMULATION_ENABLED=true. Everything is fake money.
"""
import json
import pathlib
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = "http://localhost:8080/api/v1"
BANKS = ("ALPHA", "BETA", "GAMMA")


def settings():
    env = pathlib.Path(__file__).resolve().parent.parent / ".env"
    if not env.exists():
        sys.exit("No .env file found next to docker-compose.yml")
    pairs = (line.split("=", 1) for line in env.read_text(encoding="utf-8-sig").splitlines()
             if "=" in line and not line.lstrip().startswith("#"))
    return {key.strip(): value.strip() for key, value in pairs}


def call(method, path, token=None, body=None, key=None):
    request = urllib.request.Request(BASE + path, method=method)
    request.add_header("Content-Type", "application/json")
    if token:
        request.add_header("Authorization", "Bearer " + token)
    if key:
        request.add_header("Idempotency-Key", key)
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(request, data, timeout=20) as response:
            text = response.read()
            return response.status, json.loads(text) if text else None
    except urllib.error.HTTPError as error:
        sys.exit(f"{method} {path} failed: {error.code} {error.read().decode()}")
    except OSError as error:
        sys.exit(f"Cannot reach PayMesh at {BASE} ({error}). Is it running? docker compose ps")


def login(email, password):
    return call("POST", "/auth/login", body={"email": email, "password": password})[1]["accessToken"]


def new_wallet(kind):
    email = f"{kind.lower()}-{uuid.uuid4().hex[:8]}@example.test"
    password = uuid.uuid4().hex
    call("POST", "/auth/register", body={"email": email, "password": password, "accountType": kind})
    token = login(email, password)
    return token, call("POST", "/accounts", token, {"currency": "INR"})[1]["accountId"]


def rupees(paise):
    return f"Rs {paise / 100:,.2f}"


def main():
    config = settings()
    admin = login(config.get("ADMIN_EMAIL", ""), config.get("ADMIN_PASSWORD", ""))
    call("POST", "/simulation/reset", admin)
    customer, payer = new_wallet("CUSTOMER")
    merchant, payee = new_wallet("MERCHANT")
    call("POST", f"/simulation/accounts/{payer}/fund", admin,
         {"amountMinor": 100000, "reference": "demo-" + uuid.uuid4().hex})
    order = {"payerAccountId": payer, "payeeAccountId": payee, "amountMinor": 12500, "currency": "INR"}

    def pay(key):
        return call("POST", "/payments", customer, order, key)

    def watch(payment_id):
        seen = []
        for _ in range(120):
            payment = call("GET", f"/payments/{payment_id}", customer)[1]
            if not seen or seen[-1] != payment["status"]:
                seen.append(payment["status"])
            if payment["status"] in ("SUCCESS", "FAILED"):
                break
            time.sleep(0.25)
        print("   status:", " -> ".join(seen), payment.get("failureCode") or "")
        for attempt in call("GET", f"/payments/{payment_id}/attempts", admin)[1]:
            note = ""
            if attempt["outcome"] == "SUCCESS" and attempt.get("errorCode") == "NO_ANSWER":
                note = "  (no answer at first; confirmed by asking the bank)"
            print(f"   attempt {attempt['attemptNo']}: Bank {attempt['provider']} {attempt['outcome']}{note}")

    try:
        print("\n1. A normal payment of Rs 125")
        key = uuid.uuid4().hex
        first = pay(key)[1]["paymentId"]
        watch(first)

        print("\n2. The same request sent again (same Idempotency-Key)")
        code, again = pay(key)
        print(f"   HTTP {code}, same payment: {again['paymentId'] == first}")

        print("\n3. Bank Alpha and Bank Beta are down")
        for bank in ("ALPHA", "BETA"):
            call("POST", f"/simulation/providers/{bank}/failure?mode=DOWN", admin)
        watch(pay(uuid.uuid4().hex)[1]["paymentId"])

        print("\n4. Every bank takes the money but answers too late")
        call("POST", "/simulation/reset", admin)
        for bank in BANKS:
            call("POST", f"/simulation/providers/{bank}/failure?mode=TIMEOUT", admin)
        watch(pay(uuid.uuid4().hex)[1]["paymentId"])
    finally:
        call("POST", "/simulation/reset", admin)

    print("\nNotifications arrive through Kafka: docker compose logs notification-service")
    print("\nFinal balances")
    for name, token, account in (("customer", customer, payer), ("merchant", merchant, payee)):
        balance = call("GET", f"/accounts/{account}/balance", token)[1]
        print(f"   {name}: {rupees(balance['postedMinor'])} (held {rupees(balance['heldMinor'])})")


if __name__ == "__main__":
    main()
