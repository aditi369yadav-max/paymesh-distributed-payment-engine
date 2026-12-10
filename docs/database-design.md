# Database design (MySQL 8)

Migrations: `paymesh-core/src/main/resources/db/migration`. Verified by `scripts/verify_schema.py`.

## ER diagram

```mermaid
erDiagram
    users ||--o{ accounts : owns
    users ||--o{ payment_transactions : initiates
    users ||--o{ idempotency_records : scopes
    users ||--o{ audit_logs : acts
    accounts ||--|| account_balances : "projection"
    accounts ||--o{ ledger_entries : "posted to"
    accounts ||--o{ payment_transactions : "payer / payee"
    payment_transactions ||--o{ payment_attempts : has
    payment_providers ||--o{ payment_attempts : executes
    payment_providers ||--o{ provider_settlement_records : reports
    ledger_transactions ||--|{ ledger_entries : contains
    reconciliation_reports ||--o{ reconciliation_items : finds
    outbox_events }o--|| payment_transactions : "about (logical)"

    users { bigint id PK
            char public_id UK
            varchar email UK
            varchar role }
    accounts { bigint id PK
               char public_id UK
               bigint owner_user_id FK
               varchar type
               char currency
               boolean allow_negative }
    account_balances { bigint account_id PK
                       bigint posted_minor
                       bigint held_minor }
    payment_transactions { bigint id PK
                           char public_id UK
                           bigint amount_minor
                           varchar status
                           int version
                           datetime next_action_at }
    payment_attempts { bigint id PK
                       bigint payment_id FK
                       int attempt_no
                       varchar provider_reference UK
                       varchar outcome }
    ledger_transactions { bigint id PK
                          varchar kind
                          varchar reference_type
                          varchar reference_id }
    ledger_entries { bigint id PK
                     bigint ledger_transaction_id FK
                     bigint account_id FK
                     varchar side
                     bigint amount_minor }
    idempotency_records { bigint user_id PK
                          varchar operation PK
                          varchar idem_key PK
                          char request_hash }
    outbox_events { bigint id PK
                    char event_id UK
                    json payload
                    datetime published_at }
```

`processed_events` stands alone (consumer de-duplication).

## Invariants and who enforces them

| Invariant | Database | Application |
|---|---|---|
| No overdraft | `CHECK (allow_negative OR posted - held >= 0)` | `BalanceState` under `FOR UPDATE` |
| One request, one payment | PK on `idempotency_records` (`ascii_bin`, case-sensitive) | hash comparison |
| One capture per payment | `UNIQUE(reference_type, reference_id, kind)` | state machine |
| Never both refunded and reversed | unique generated column | state machine |
| One live attempt per payment | unique generated column over `IN_FLIGHT`/`UNKNOWN` | claim with `SKIP LOCKED` |
| One successful attempt per payment | unique generated column | outcome policy |
| Ledger and audit are append-only | `BEFORE UPDATE/DELETE` triggers | no update path in code |
| Debits equal credits | **not enforceable** (no deferred constraints in MySQL) | `Journal` constructor + reconciliation |

Triggers are a guard against bugs, not against a hostile DBA (`TRUNCATE` and `DROP` bypass them). The production hardening step is to revoke `UPDATE, DELETE, DROP` on ledger tables from the application user and run migrations as a different user.

With binary logging on (the MySQL 8 default), a non-`SUPER` user can create triggers only if `log_bin_trust_function_creators=1`. The Compose setup must set it.

## Why a balance table if the ledger is the truth?

`account_balances` is a projection updated in the **same transaction** as the entries, which gives an O(1) balance check and a row to lock. Reconciliation recomputes it from `ledger_entries` and reports any drift. It is never served from Redis for a financial decision.

## Key indexes

| Query | Index |
|---|---|
| worker picks due payments | `payment_transactions(status, next_action_at)` |
| user's payment history (keyset) | `payment_transactions(user_id, id)` |
| account statement (keyset) | `ledger_entries(account_id, id)` |
| outbox relay | `outbox_events(published_at, next_attempt_at, id)` |
| settlement matching | `provider_settlement_records(provider_id, provider_reference)` |

Keyset pagination avoids the cost of large `OFFSET`s.

## Isolation

Money-path transactions run at `READ COMMITTED` with explicit row locks. See [ADR-0004](adr/0004-locking-and-isolation.md).
