# ADR-0003: Holds on the balance row; ledger records only real movement

**Status:** accepted

**Context.** Funds must be reserved while the bank is working.

**Alternatives.**
1. Post to a suspense account at acceptance and move or return it later: fully visible in the ledger, but every failure writes two journals.
2. Keep `held_minor` beside the balance and post only on success.

**Decision.** Option 2.

**Consequences.** Failed payments create no ledger entries. Hold history lives in payment records, and reconciliation must check that holds match open payments.

Refunds are full-amount book transfers inside PayMesh. Partial refunds and bank-side refunds are out of scope.
