# PayMesh

**Distributed Payment Switch & Transaction Reliability Engine.** A simulation: no real banks, credentials or money.

Payment systems must not debit twice, overspend, lose events or guess after a timeout. PayMesh is a study of how to guarantee that with Java 21, MySQL, Kafka and Redis.

## Status

Early. Payments run end to end against simulated banks publish events and can be reconciled, with metrics for monitoring.

| Part | State |
|---|---|
| Architecture, diagrams, ADRs | written |
| MySQL schema and guards | verified on MySQL 8.0, locally and in CI |
| Domain core (money, ledger rules, state machine, failover policy, routing, algorithms) | 29 tests pass |
| Maven build, Docker Compose, CI workflow | verified |
| Spring Boot app: registration, JWT login, roles, rate limit | tests pass in CI |
| Wallets, double-entry posting, funding, statements | tests pass in CI |
| Payment APIs, idempotency, holds, refunds, history | tests pass in CI |
| Bank simulator, routing, circuit breaker, failover, recovery | tests pass in CI |
| Transactional outbox, Kafka, notification service, dead-letter topic | tests pass in CI |
| Reconciliation with bank settlement reports | tests pass in CI |
| Redis rate limiting, metrics, structured logs, Apache, Prometheus and Grafana | tests pass in CI |
| Failure lab: nine faults injected into the running system | 9 of 9 passed in one local run ([results](docs/failure-lab-results.md)) |
| Load tests (`load/README.md`) | two bottlenecks fixed; at 100 users a queue still builds ([results](docs/load-results.md)) |
| Sentinel: alerts from rules and statistics, read-only, optional LLM wording ([details](docs/sentinel.md)) | done; model path not tried with a real key |
| Web dashboard | not started |

Benchmarks, failure-lab results and screenshots will appear when they exist. See the [implementation plan](docs/implementation-plan.md).

## Architecture

```mermaid
flowchart LR
    client([Client]) --> apache[Apache] --> core[paymesh-core<br/>modular monolith]
    core --> mysql[(MySQL)]
    core -.-> redis[(Redis)]
    core --> banks[provider simulator]
    core -- outbox --> kafka[[Kafka]] --> notif[notifications]
    sentinel[Sentinel, read-only] --> prometheus[Prometheus]
```

## Run what exists

Everything, with the Sentinel operations page at http://localhost:8095 (fill in `.env` first):

```bash
docker compose --profile monitoring --profile sentinel up -d --build
```

Domain tests (JDK 21 and Maven):

```bash
mvn verify
```

Without Maven, on Ubuntu: `sudo apt-get install junit5 && ./scripts/test-domain.sh`

Schema checks (Docker and Python 3):

```bash
cp .env.example .env          # then fill in the two passwords
docker compose up -d --wait mysql
python3 -m venv .venv && . .venv/bin/activate && pip install pymysql cryptography
set -a && . ./.env && set +a
python scripts/verify_schema.py
```

The script needs an empty database. To rerun: `docker compose down -v` first (this deletes the local MySQL data).

## Run the application

Fill in `JWT_SECRET`, `ADMIN_EMAIL` and `ADMIN_PASSWORD` in `.env`, then:

```bash
docker compose up -d --build
```

With `SIMULATION_ENABLED=true`, `python scripts/demo.py` walks through a payment, a duplicate request, a bank outage, a timeout and reconciliation.

Swagger UI: http://localhost:8080/swagger-ui.html. If you ran the schema check first, the database already has tables and the app will refuse to start; `docker compose down -v` clears it (deletes local data).

## Front door and monitoring

Apache serves the API at http://localhost:8088. Monitoring is optional:

```bash
docker compose --profile monitoring up -d
```

Grafana is at http://localhost:3000 (user `admin`, password your `ADMIN_PASSWORD`), dashboard "PayMesh". Prometheus is at http://localhost:9090.

## Documentation

[Architecture](docs/architecture.md) · [Low-level design](docs/lld.md) · [Database](docs/database-design.md) · [API](docs/api-design.md) · [Routing](docs/payment-routing.md) · [Ledger](docs/ledger-design.md) · [Kafka](docs/kafka-design.md) · [Failure recovery](docs/failure-recovery.md) · [Performance testing](docs/performance-testing.md) · [Sentinel](docs/sentinel.md) · [Decisions](docs/design-decisions.md)

## Key trade-offs

* Modular monolith, so a payment, its balances, ledger and events commit atomically.
* Ambiguous bank results are verified and voided before another bank is tried; the price is slower resolution.
* Payment execution does not depend on Kafka or Redis.
