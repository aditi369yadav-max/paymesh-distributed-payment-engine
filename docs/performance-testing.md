# Performance testing

Measured results are in `load-results.md`; how to repeat them is in `load/README.md`.

## First finding: payments queued behind each other

At 20 users the first run (commit f0d7ae4) accepted 13.2 payments a second and finished 2.2 a second, so half took more than 66 s. The cause was that one thread ran payments one after another, spending most of its time waiting for a bank. Payments now run on parallel workers (`PAYMENT_WORKERS`, default 16), each claimed only when a worker is free. A worker holds no database connection while it waits for the bank.

After that change (commit 37886f8) 20 users were served in step: 13.0 finished a second, p50 0.4 s.

## Second finding: the queue query slowed down as history grew

At 100 users the same commit finished only 11.8 to 14.5 payments a second while loaded, and a queue built up. One contributor, measured separately on MySQL 8.0: with 12,000 payments and 2,657 queued, the query that picks the next one walked 9,344 rows of finished history (4 ms). It is now one query per status on the `(status, next_action_at)` index, under 0.1 ms. It was **not** the main limit: the next 100-user run (commit 56e292a, freshly restarted app) finished only 6.0 a second while loaded.

## Third finding: payments were picked one at a time

That run recorded 53 ms to pick a payment, 355 ms to execute one and 166 ms per bank call. A single dispatcher picking one per 53 ms can start at most about 19 a second, while 16 workers could execute about 45. It now picks as many as there are free workers in one transaction.

Re-measured at 100 users (commit ab9e4a4), against the last comparable run before it (commit 37886f8, also on a warmed-up app):

| 100 users, 60 s | 37886f8 | ab9e4a4 |
|---|---|---|
| Accepted per second | 57.4 | 58.2 |
| Finished per second while loaded | 13.6 | 24.7 |
| Accepted to finished, p50 / p95 | 63.7 / 99.8 s | 35.3 / 47.4 s |
| Time to accept, p50 / p95 | 99 / 450 ms | 130 / 530 ms |

## Where it stands

At 100 users payments still arrive faster than they finish (58 against 25 a second), so a queue builds and drains afterwards. After the load stopped it drained 2,036 payments in 50 s, about 40 a second. These are single runs with the app, database, Kafka and load generator sharing one laptop, so treat differences of a few per cent, or the exact ceiling, as unknown. Not attempted: more workers, a larger connection pool, and a separate machine for the load. The 500 and 1,000 user steps and the soak test were not run.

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

Each report records the git commit, host CPU count and the CPU and memory given to Docker. Numbers from a laptop describe that laptop, not production capacity.
