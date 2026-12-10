# ADR-0007: Verify, void, then fail over

**Status:** accepted

**Context.** After a timeout the bank may have moved money, may be about to, or may never have heard of the request.

**Decision.** Persist a unique provider reference **before** calling. On ambiguity enter `UNKNOWN` and query the status. `NOT_FOUND` permits failover only after the provider confirms a **void** of that reference.

**Alternatives.** Retry on another provider immediately (risk of double charge); retry the same provider with the same reference (safe but cannot escape an outage); always escalate to humans (safe, unusable).

**Consequences.** Slower resolution and funds held longer. The design assumes the provider offers idempotent charge, status and void. A real provider without void would force same-provider retry plus manual reconciliation.
