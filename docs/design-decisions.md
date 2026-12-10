# Design decisions

| ADR | Decision |
|---|---|
| [0001](adr/0001-modular-monolith.md) | Modular monolith for the money path |
| [0002](adr/0002-integer-minor-units.md) | Integer minor units for money |
| [0003](adr/0003-holds-and-ledger.md) | Holds on the balance row, ledger posts only on real movement |
| [0004](adr/0004-locking-and-isolation.md) | Row locks for balances, optimistic versions for payments, READ COMMITTED |
| [0005](adr/0005-idempotency.md) | Idempotency by unique key in the business transaction |
| [0006](adr/0006-db-work-queue.md) | MySQL work queue drives execution, not Kafka |
| [0007](adr/0007-ambiguous-outcomes.md) | Verify, void, then fail over |
| [0008](adr/0008-transactional-outbox.md) | Polling transactional outbox |
| [0009](adr/0009-sentinel-isolation.md) | AI is separate, read-only and optional |
| [0010](adr/0010-gateway-and-rate-limiting.md) | Apache at the edge, rate limiting in the application |
| [0011](adr/0011-explicit-sql-for-money.md) | Explicit SQL for balances and the ledger |
