# PayMesh: Low-Level Design

## 1. Packages

```text
io.paymesh.domain            (module paymesh-domain, JDK only)
  money         Money
  payment       PaymentStatus, AttemptOutcome, OutcomePolicy
  ledger        EntrySide, Posting, Journal, BalanceState
  routing       ProviderSnapshot, RoutingStrategy, RoutingStrategies, ProviderRouter
  idempotency   RequestFingerprint, InFlightRequests
  algorithms    LruCache, SlidingWindowRateLimiter, RetryScheduler,
                BoundedDedupSet, BoundedEventQueue

io.paymesh.core              (module paymesh-core, Spring Boot)
  auth, account, ledger, payment, routing, reconciliation, simulation
      each: api (controller, DTOs) / service / persistence
  platform: security, ratelimit, idempotency, outbox, audit, error
```

## 2. Domain class diagram

```mermaid
classDiagram
    class Money { +long minorUnits; +String currency; +plus(Money); +minus(Money) }
    class Journal { +Kind kind; +List~Posting~ postings; +capture()$; +refund()$; +reversal()$; +funding()$ }
    class Posting { +long accountId; +EntrySide side; +Money amount }
    class BalanceState { +long posted; +long held; +available(); +hold(amount); +release(amount); +apply(side, amount) }
    class PaymentStatus { <<enum>> +canTransitionTo(PaymentStatus); +transitionTo(PaymentStatus) }
    class OutcomePolicy { +afterAttempt(AttemptOutcome); +afterVerification(ProviderState) }
    class ProviderRouter { +rank(amountMinor, alreadyTried, providers) }
    class RoutingStrategy { <<interface>> +order(List~ProviderSnapshot~) }
    class RoutingStrategies { +roundRobin()$; +lowestLatency()$; +highestSuccessRate()$; +weighted(random)$; +healthBased()$ }
    Journal *-- Posting
    Posting --> Money
    ProviderRouter --> RoutingStrategy
    RoutingStrategies ..> RoutingStrategy : creates
```

## 3. Payment state machine

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> PENDING: funds held
    CREATED --> FAILED: rejected
    PENDING --> PROCESSING: worker claims
    PENDING --> FAILED: no provider, attempts exhausted
    PROCESSING --> SUCCESS: provider confirms
    PROCESSING --> FAILED: final decline
    PROCESSING --> PENDING: safe to retry
    PROCESSING --> UNKNOWN: ambiguous
    UNKNOWN --> SUCCESS: verified
    UNKNOWN --> FAILED: verified declined
    UNKNOWN --> PENDING: reference voided
    SUCCESS --> REFUNDED
    SUCCESS --> REVERSED
    FAILED --> [*]
    REFUNDED --> [*]
    REVERSED --> [*]
```

`CREATED` exists only inside the creating transaction; clients first see `PENDING` or `FAILED`.

## 4. Transaction boundaries

**No database transaction is ever open during a provider call.**

| Tx | Contents | Locks |
|---|---|---|
| T1 accept | insert idempotency record, payment, hold, outbox `PaymentCreated` | payer balance `FOR UPDATE` |
| T2 claim | `PENDING -> PROCESSING`, set lease, insert attempt `IN_FLIGHT` with provider reference, outbox | payment row (`FOR UPDATE SKIP LOCKED`) |
| (no tx) | HTTP call to provider with timeout | none |
| T3 settle | attempt outcome, payment status, journal + balances on success, release hold, outbox | payment row, then balances in ascending account id |

Lock order is always **payment, then balances by ascending id**. T1 has no payment row yet and takes only the payer balance, so it cannot form a cycle.

If the process dies between T2 and T3, the lease expires and the recovery job moves the payment to `UNKNOWN` for verification. It never resends.

## 5. Idempotency algorithm

```text
hash = SHA-256(length-prefixed canonical fields)
BEGIN
  INSERT idempotency_records(user, operation, key, hash, resource_id)
  ... create payment, hold funds ...
COMMIT
on duplicate-key:
  ROLLBACK
  row = SELECT by (user, operation, key)        -- new transaction
  row.hash == hash ? return original resource (200) : 422 IDEMPOTENCY_KEY_REUSED
```

A concurrent duplicate blocks on the unique index until the first commits, then takes the duplicate-key path. If the first rolls back, the second proceeds. No "in progress" row can be left behind.

A rejected payment (insufficient funds) is committed as `FAILED`, so replaying the key returns the same answer rather than trying again later.

## 6. Data structures and algorithms

| # | Structure | Where | Why | Time | Space | Authoritative copy |
|---|---|---|---|---|---|---|
| 1 | HashMap (`ConcurrentHashMap`) | `InFlightRequests` | Coalesce identical requests running at once in one JVM | O(1) avg | O(in-flight) | MySQL unique key |
| 2 | Priority queue (binary heap) | `RetryScheduler` | Always wake for the earliest due retry | offer/poll O(log n), peek O(1) | O(n) | `next_action_at` column |
| 3 | Bounded queue (`ArrayBlockingQueue`) | `BoundedEventQueue` | Back-pressure between producer and consumer threads | O(1) | O(capacity) | outbox table |
| 4 | HashSet + FIFO | `BoundedDedupSet` | Skip recently seen event ids cheaply | O(1) avg | O(capacity) | `processed_events` |
| 5 | LRU (`LinkedHashMap`, access order) | `LruCache` | Provider and account metadata. Never balances | O(1) | O(capacity) | MySQL |
| 6 | Sliding window log (map of deques) | `SlidingWindowRateLimiter` | Exact limit with no boundary burst; fallback when Redis is down | amortised O(1) | O(keys x limit) | Redis |
| 7 | Prefix-sum weighted pick | `RoutingStrategies.weighted` | Traffic split by weight | O(n) per pick | O(n) | provider config |
| 8 | Modular counter | `RoutingStrategies.roundRobin` | Even rotation | O(n) to rotate the failover list | O(n) | in-memory |
| 9 | Max-heap by health score | `RoutingStrategies.healthBased` | Order providers best first | O(n log n) | O(n) | metrics |

**Custom versus library.** Items 1, 3 and 5 are thin wrappers over JDK structures, because rewriting them adds bugs and nothing else. In production, item 5 would be Caffeine (better hit ratio, less lock contention), item 6 a Redis Lua script or Bucket4j, and circuit breaking uses Resilience4j rather than anything hand-written. The routing strategies are business policy, so they are ours.

## 7. Error contract

RFC 9457 `application/problem+json` with a stable `code`. Stack traces and SQL never leave the server.
