# PayMesh

**Distributed payment switch and transaction reliability engine**, built with Java 21, Spring Boot, MySQL, Kafka and Redis.

> A simulation. It uses fake banks and fake money, and connects to no real financial system.

A payment system must not debit twice, overspend, lose an event, or guess after a bank times out. PayMesh shows how to guarantee each of these, then breaks itself on purpose to check.

## What it guarantees

| Risk | How it is prevented | Failure-lab check |
|---|---|---|
| Client sends the same payment twice | `Idempotency-Key`, unique in the database | 20 identical requests at once made 1 payment |
| Many payments drain one wallet | row locks on balances, money held before the bank is called | 40 at once on a wallet that affords 10: exactly 10 paid |
| Bank charges but never answers | ask the bank for the status and void before trying another | no payment was charged at two banks |
| Application dies mid-payment | the work queue lives in MySQL and claims expire | killed mid-payment, all 5 finished after restart |
| Kafka is down | transactional outbox | payments finished; backlog published within 22 s of restart |
| Event delivered twice | consumers record what they have processed | one notification per payment |
| Redis is down | rate limiter falls back to memory | payments kept working |
| Database is down | refuse with 503 | nothing accepted; resending created no duplicates |
| Records drift apart | double-entry, immutable ledger and bank reconciliation | balances and ledger entries matched |

All nine experiments passed in one run on one laptop: [full results](docs/failure-lab-results.md).

## Architecture

```mermaid
flowchart LR
    client([Client]) --> apache[Apache] --> core[paymesh-core<br/>modular monolith]
    core --> mysql[(MySQL<br/>ledger, queue, outbox)]
    core -.-> redis[(Redis<br/>rate limits)]
    core --> banks[3 simulated banks]
    core -- outbox --> kafka[[Kafka]] --> notif[notification service]
    prom[Prometheus] --> core
    grafana[Grafana] --> prom
    sentinel[Sentinel<br/>read-only] --> prom
```

| Module | Contents |
|---|---|
| `paymesh-domain` | money, ledger rules, payment state machine, routing and failover, with no framework |
| `paymesh-core` | REST API, security, payments, ledger, execution, reconciliation |
| `provider-simulator` | the fake banks, with injectable failures |
| `notification-service` | Kafka consumer with a dead-letter topic |
| `sentinel` | Python operations assistant |

## Run it

You need Docker. Copy `.env.example` to `.env` and fill in `DB_PASSWORD`, `DB_ROOT_PASSWORD`, `JWT_SECRET` (32+ characters), `ADMIN_EMAIL` and `ADMIN_PASSWORD` (12+ characters). Set `SIMULATION_ENABLED=true` for the demo. Never commit `.env`.

```bash
docker compose --profile monitoring --profile sentinel up -d --build
python scripts/demo.py      # payment, duplicate, bank outage, timeout, reconciliation
```

| What | Where |
|---|---|
| API explorer (Swagger) | http://localhost:8080/swagger-ui.html |
| API behind Apache | http://localhost:8088 |
| Sentinel | http://localhost:8095 |
| Grafana (user `admin`, your `ADMIN_PASSWORD`) | http://localhost:3000 |
| Prometheus | http://localhost:9090 |

Leave out the two `--profile` options to run only the payment system.

![Grafana dashboard during the demo run](docs/images/grafana.png)

## Sentinel

A separate service that watches metrics and logs and explains what is wrong. Rules and statistics raise the alerts, not a language model. It has no PayMesh login and no network route to the database, Kafka, Redis or the banks. With an API key a model can reword findings, and its answer is discarded if it cites evidence or numbers that do not exist. [Design and limits](docs/sentinel.md).

<img src="docs/images/sentinel.png" alt="Sentinel with the database and all three banks stopped" width="640">

## Performance

Measured with Locust. App, database, Kafka and load generator shared one laptop (8 logical CPUs, 3.7 GB for Docker), single runs of 30 s (20 users) and 60 s (100 users).

| Users | Commit | Accepted /s | Finished /s while loaded | Accepted to finished, p50 |
|---|---|---|---|---|
| 20, before fixes | f0d7ae4 | 13.2 | 2.2 | 66.1 s |
| 20, parallel workers | 37886f8 | 13.0 | 13.0 | 0.4 s |
| 100, batched claiming | ab9e4a4 | 58.2 | 24.7 | 35.3 s |

At 100 users payments still arrive faster than they finish, so a queue builds and drains afterwards. The money checks passed in every run. [How the bottlenecks were found](docs/performance-testing.md) · [raw reports](docs/load-results.md)

## Tests

CI runs the Java tests (against real MySQL and Kafka through Testcontainers), the schema checks and the Sentinel tests on every push.

```bash
mvn verify                                   # Java: JDK 21, Maven, Docker
cd sentinel && pip install -r requirements-dev.txt && python -m pytest
python scripts/failure_lab.py                # against the running system
```

Load tests: [load/README.md](load/README.md).

## Key trade-offs

* A modular monolith, so a payment, its balances, ledger entries and events commit in one transaction.
* An unclear bank result is verified and voided before another bank is tried. The price is slower resolution.
* Payment execution does not depend on Kafka or Redis.
* MySQL is the work queue: crash-safe, with no second system to keep in step.

## Not done

* No web front end beyond Swagger, Grafana and the Sentinel page. Not hosted online.
* Reconciliation checks the whole payment history in one request, so it slows down as history grows.
* 500 and 1,000 user tests and a soak test were not run.
* Sentinel's language-model path has been tested only against a fake API, and its thresholds are fixed.
* Not production software: single database, single Kafka broker, one machine.

## Documentation

[Architecture](docs/architecture.md) · [Low-level design](docs/lld.md) · [Database](docs/database-design.md) · [API](docs/api-design.md) · [Routing](docs/payment-routing.md) · [Ledger](docs/ledger-design.md) · [Kafka](docs/kafka-design.md) · [Failure recovery](docs/failure-recovery.md) · [Sentinel](docs/sentinel.md) · [Decisions](docs/design-decisions.md)
