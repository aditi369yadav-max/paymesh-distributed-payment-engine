# ADR-0005: Idempotency by unique key in the business transaction

**Status:** accepted

**Alternatives.** Redis `SETNX` (fast, but not atomic with the MySQL write and can lose keys); a separate "in progress" row committed first (can be orphaned by a crash); a unique row inserted in the same transaction as the payment.

**Decision.** The third. Keys are scoped by user and operation, compared case-sensitively, and stored with a SHA-256 of the canonical request.

**Consequences.** Atomic and crash-safe. A concurrent duplicate waits on the index lock for the first transaction, which is short because it never includes a network call. Records are kept indefinitely for now; production would define a retention window.
