# Performance testing

Measured results are in `load-results.md`; how to repeat them is in `load/README.md`.

## First finding: payments queued behind each other

At 20 users the first run (commit f0d7ae4) accepted 13.2 payments a second and finished 2.2 a second, so half took more than 66 s. The cause was that one thread ran payments one after another, spending most of its time waiting for a bank. Payments now run on parallel workers (`PAYMENT_WORKERS`, default 16), each claimed only when a worker is free. A worker holds no database connection while it waits for the bank.

## Plan (Phase 9, Python Locust)

| Scenario | Users | Checks afterwards |
|---|---|---|
| Normal processing | 20 | baseline |
| Concurrency steps | 100, 500, 1000 | where latency bends |
| Duplicate requests | 100 | payments created equals unique keys |
| Provider downtime | 100 | failover rate, no stuck holds |
| High volume (soak) | 200, 30 min | memory, pool, outbox backlog |

Recorded: requests/s, successful and failed payments, p50, p95, p99, error percentage. Acceptance (202) latency and end-to-end completion latency are reported **separately**.

Every run ends with the ledger verification queries; a fast run that breaks an invariant is a failed run.

Each report records the git commit, host CPU and RAM, container limits, pool sizes and the exact command. Numbers from a laptop describe that laptop, not production capacity.
