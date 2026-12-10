# ADR-0011: Explicit SQL for balances and the ledger

**Status:** accepted

**Context.** Correctness on the money path depends on which rows are locked, in what order, and when each statement runs.

**Alternatives.** JPA entities with `@Lock(PESSIMISTIC_WRITE)` (less code, but flush timing and cached state are implicit); jOOQ (type safe, but code generation to set up); Spring `JdbcClient`.

**Decision.** `JdbcClient` for accounts, balances and the ledger. JPA stays for simple records such as users.

**Consequences.** Every lock is visible in the code. Column names are checked only by tests against a real MySQL.
