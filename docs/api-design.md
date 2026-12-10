# API design and interaction diagrams

Base path `/api/v1`. JSON. Bearer JWT except register and login. Errors are `application/problem+json`.

## Endpoints

| Method and path | Role | Notes |
|---|---|---|
| POST `/auth/register` | public | creates `CUSTOMER` or `MERCHANT` only |
| POST `/auth/login` | public | returns short-lived JWT; rate limited by IP and email |
| GET `/auth/me` | any signed-in user | current profile |
| POST `/accounts` | CUSTOMER, MERCHANT | one wallet per currency |
| GET `/accounts/{id}`, `/accounts/{id}/balance` | owner, OPERATOR | `posted`, `held`, `available` |
| POST `/payments` | CUSTOMER | requires `Idempotency-Key`; returns 202 |
| GET `/payments/{id}`, `/payments` | owner, OPERATOR | keyset pagination (`cursor`, `limit<=100`) |
| POST `/payments/{id}/refund` | payee, OPERATOR, ADMIN | requires `Idempotency-Key`; full refund only |
| GET `/ledger/accounts/{id}` | owner, OPERATOR | keyset pagination |
| GET `/ledger/transactions/{id}` | OPERATOR | all postings of a journal |
| GET `/routing/providers`, `/routing/metrics` | ADMIN, OPERATOR, OBSERVER | |
| GET `/payments/{id}/attempts` | ADMIN, OPERATOR, OBSERVER | which banks were tried |
| PUT `/routing/strategy` | ADMIN | audited |
| POST `/reconciliation/run` | ADMIN, OPERATOR | audited |
| GET `/reconciliation/reports`, `/reports/{id}` | ADMIN, OPERATOR, OBSERVER | |
| POST `/simulation/providers/{code}/settlements/{reference}/tamper` | ADMIN | falsifies the simulated bank's record |
| POST `/simulation/providers/{id}/failure`, `/recovery`, `/simulation/reset` | ADMIN | disabled unless `SIMULATION_ENABLED=true` |
| POST `/simulation/accounts/{id}/fund` | ADMIN | added to the brief: wallets need a way to get money |
| GET `/actuator/health`, `/actuator/metrics` | health public, metrics internal | |

`OBSERVER` is a GET-only role for a monitoring client. Nothing creates such a user today: Sentinel reads metrics and logs and has no login.

A resource you do not own returns 404, not 403, so ids cannot be probed.

## Create payment

```http
POST /api/v1/payments
Authorization: Bearer <jwt>
Idempotency-Key: 7f0c2a4e-...

{ "payerAccountId": "…", "payeeAccountId": "…", "amountMinor": 125000, "currency": "INR" }
```

```json
{ "paymentId": "…", "status": "PENDING", "amountMinor": 125000, "currency": "INR", "createdAt": "…" }
```

| Case | Result |
|---|---|
| new | 202 |
| same key, same body | 200 with the original payment |
| same key, different body | 422 `IDEMPOTENCY_KEY_REUSED` |
| insufficient funds | 202 with `status: FAILED`, `failureCode: INSUFFICIENT_FUNDS` |
| validation error | 400 `VALIDATION_FAILED` |
| rate limited | 429 with `Retry-After` |

## Sequence: successful payment

```mermaid
sequenceDiagram
    participant C as Client
    participant API as Payment API
    participant DB as MySQL
    participant W as Payment worker
    participant P as Provider
    C->>API: POST /payments + Idempotency-Key
    API->>DB: T1: idem record, payment PENDING, hold, outbox
    DB-->>API: commit
    API-->>C: 202 PENDING
    W->>DB: T2: claim, PROCESSING, attempt IN_FLIGHT (ref)
    W->>P: charge(ref, amount), timeout 2s
    P-->>W: SUCCESS
    W->>DB: T3: SUCCESS, journal, balances, release hold, outbox
    C->>API: GET /payments/{id}
    API-->>C: SUCCESS
```

## Sequence: ambiguous outcome and safe failover

```mermaid
sequenceDiagram
    participant W as Worker
    participant DB as MySQL
    participant A as Bank Alpha
    participant B as Bank Beta
    W->>A: charge(ref-1)
    Note over W,A: read timeout: money may or may not have moved
    W->>DB: attempt UNKNOWN, payment UNKNOWN (hold stays)
    W->>A: GET status(ref-1)
    alt Alpha says SUCCEEDED
        W->>DB: settle as SUCCESS
    else Alpha says DECLINED
        W->>DB: FAILED, release hold
    else Alpha says NOT_FOUND
        W->>A: void(ref-1), so a late arrival is refused
        A-->>W: VOIDED
        W->>DB: attempt VOIDED, payment PENDING
        W->>B: charge(ref-2)
    else PENDING or unreachable
        W->>DB: stay UNKNOWN, check again with backoff
    end
```

`NOT_FOUND` alone is **not** proof of safety: the original request may still be on the wire. The void is the fence.

## Sequence: refund

```mermaid
sequenceDiagram
    participant M as Merchant
    participant API as Payment API
    participant DB as MySQL
    M->>API: POST /payments/{id}/refund + Idempotency-Key
    API->>DB: lock payment, then both balances
    alt status SUCCESS and payee has funds
        API->>DB: REFUND journal, REFUNDED, outbox
        API-->>M: 200
    else
        API-->>M: 409 INVALID_STATE or INSUFFICIENT_FUNDS
    end
```

Refunds are a book transfer inside PayMesh and do not call the bank. A real rail would need the same ambiguous-outcome handling as charges.
