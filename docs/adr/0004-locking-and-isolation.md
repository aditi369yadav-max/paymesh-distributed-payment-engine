# ADR-0004: Locking and isolation

**Status:** accepted

**Decision.**
* **Balances: pessimistic** (`SELECT ... FOR UPDATE`, ascending account id). They are the contended rows; optimistic retries would thrash on a hot account.
* **Payments: optimistic** (`@Version`). Conflicts are rare and a lost update must fail loudly. Workers additionally claim with `FOR UPDATE SKIP LOCKED`.
* **Isolation: READ COMMITTED** on money-path transactions. Correctness comes from explicit locks and constraints, not snapshot behaviour, and it takes fewer gap locks than MySQL's default `REPEATABLE READ`.

**Alternatives.** `SERIALIZABLE` (simple to reason about, far more lock waits and deadlocks); a single atomic `UPDATE ... WHERE posted - held >= ?` (very good for holds, but settlement still needs two rows locked consistently).

**Consequences.** Every balance write must follow the lock order. Deadlock victims are retried a bounded number of times.
