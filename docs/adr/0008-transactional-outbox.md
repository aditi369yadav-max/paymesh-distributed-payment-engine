# ADR-0008: Polling transactional outbox

**Status:** accepted

**Alternatives.** Publish after commit (events lost on crash); publish before commit (events for changes that never happened); Debezium CDC (excellent, but another stateful system to run); polling relay.

**Decision.** Polling relay with `SKIP LOCKED` batches.

**Consequences.** At-least-once publishing, some extra database load, latency bounded by the poll interval. Published rows need periodic cleanup.
