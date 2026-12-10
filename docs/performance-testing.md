# Performance testing

**No benchmarks have been run. There are no results to report yet.** The load test is written (`load/README.md`).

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
