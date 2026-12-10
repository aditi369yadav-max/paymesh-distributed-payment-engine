# Implementation plan

A box is ticked only when the code exists **and** has been run.

## Folder structure (target)

```text
paymesh-distributed-payment-engine/
  pom.xml                     parent
  paymesh-domain/             pure Java core                         [exists]
  paymesh-core/               Spring Boot modular monolith           [exists]
    src/main/java/io/paymesh/core/{auth,account,ledger,payment,routing,reconciliation,simulation,platform}
    src/main/resources/db/migration/
    src/test/java/            unit, integration (Testcontainers), concurrency
  provider-simulator/         Spring Boot                            [exists]
  notification-service/       Spring Boot Kafka consumer
  sentinel/                   FastAPI, scikit-learn
  dashboard/                  React + TypeScript
  loadtest/                   Locust
  infra/{apache,mysql,prometheus,grafana}/
  docker-compose.yml
  .github/workflows/ci.yml
  scripts/                                                           [exists]
  docs/                                                              [exists]
```

Folders are created when they get real content.

## Phases

**Phase 1: foundation**
- [x] Architecture, LLD, diagrams, ADRs
- [x] MySQL schema, verified on MySQL 8.0
- [x] Domain core: money, state machine, ledger rules, outcome policy, routing, algorithms, with tests
- [x] Maven build, Docker Compose MySQL, CI
- [x] Spring Boot skeleton, error handling, JWT auth and roles

**Phase 2: accounts and ledger.** Wallets, funding, posting, concurrency tests on Testcontainers. (done)

**Phase 3: payments and idempotency.** APIs, state transitions, holds, refunds, duplicate-request tests. (done)

**Phase 4: providers and routing.** Simulator, strategies wired in, timeouts, circuit breaker, verification and recovery workers. (done)

**Phase 5: outbox and Kafka.** Relay, consumers, de-duplication, DLT, notification service. (done)

**Phase 6: reconciliation.** Settlement import, checks, reports, injected-mismatch tests. (done)

**Phase 7: Redis, rate limiting, observability.** Metrics, Grafana dashboards, structured logs, Apache. (done)

**Phase 8: failure lab.** Run each scenario and record results. (done)

**Phase 9: load testing.** Locust, real reports. (done up to 100 users)

**Phase 10: Sentinel.** (done)

**Phase 11: dashboard, CI, README, screenshots.** (done except a web dashboard)

## Risks and consistency challenges

| Risk | Mitigation | Tested by |
|---|---|---|
| Double debit from client retries | ADR-0005 | concurrent same-key test |
| Double charge after timeout | ADR-0007 | simulator timeout-then-succeed test |
| Overdraft under concurrency | row lock + `CHECK` | parallel transfer test |
| Crash between bank success and our commit | lease, `UNKNOWN`, verify | kill-process test |
| Two workers take one payment | `SKIP LOCKED` + unique live attempt | multi-worker test |
| Late success after we gave up | void fence; reconciliation `STATUS_MISMATCH` | delayed-response test |
| Deadlocks | fixed lock order, bounded retry | stress test |
| Lost or duplicated events | outbox + `processed_events` | broker-down and redelivery tests |
| Refund races | payment lock + unique compensation key | parallel refund test |
| Scope too large to defend in an interview | phase gates; each phase readable on its own | you can explain every ADR |
| 8 GB laptop cannot run the whole stack | Compose profiles, memory limits | measured in Phase 7 |
