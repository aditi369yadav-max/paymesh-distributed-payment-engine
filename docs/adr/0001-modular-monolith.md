# ADR-0001: Modular monolith for the money path

**Status:** accepted

**Context.** Accepting and settling a payment changes the payment, a balance, the ledger and the outbox. These must all happen or none.

**Alternatives.**
1. Microservices per domain with sagas: independent scaling and deploys, but partial failure, compensations and temporary imbalance between services.
2. Unstructured monolith: atomic, but boundaries erode.
3. Modular monolith: atomic, with enforced module boundaries.

**Decision.** Option 3. Extract only the provider simulator (it models an external party), notification (non-critical consumer) and Sentinel (different runtime and trust level).

**Consequences.** One deploy unit and one database for core; a bug in reconciliation can affect payment capacity; modules cannot scale separately. In exchange, no distributed transaction exists on the money path. Module interfaces leave a route to extraction if load ever justifies it.
