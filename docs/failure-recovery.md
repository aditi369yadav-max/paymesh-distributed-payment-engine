# Failure recovery and fault tolerance

> These are **design expectations**. None has been exercised yet. Results go here when the failure lab runs (Phase 8).

## Overview

```mermaid
flowchart TB
    call[Provider call] --> r{result}
    r -->|success| ok[capture]
    r -->|declined| fail[release hold]
    r -->|not sent / rejected| fo[fail over with backoff]
    r -->|ambiguous| unk[UNKNOWN]
    unk --> v[status check]
    v -->|final| ok
    v -->|final decline| fail
    v -->|not found| void[void reference] --> fo
    v -->|cannot tell| back[exponential backoff] --> v
    back -->|too old| manual[flag for operator, hold stays]
    cb[Circuit breaker per provider] -.excludes.-> fo
    hc[Health checks] -.excludes.-> fo
    lease[Lease expiry on PROCESSING] --> unk
```

Money is never released or captured on a guess. A payment that cannot be resolved stays `UNKNOWN` with funds held until an operator acts.

## Scenarios

| Scenario | What happens | Detection | Response | Consistency | Recovery |
|---|---|---|---|---|---|
| Provider down | connects refused | connect error, health check | `NOT_SENT`, circuit opens, other providers | nothing was sent | half-open probes close the circuit |
| Provider timeout | no reply in time | read timeout | `UNKNOWN`, verify, void | hold stays until proven | verification loop |
| Kafka consumer crash | lag grows | consumer lag metric | rebalance | payments unaffected; redelivery de-duplicated | restart resumes from last offset |
| Duplicate request | same key again | unique key | return original | one debit | none needed |
| DB connection lost | transactions abort | pool errors, health `DOWN` | reject new payments (503) | atomic rollback; if lost after the bank call, payment stays `PROCESSING` | lease expiry, verify |
| High concurrency | lock waits, pool pressure | latency, pool metrics | row locks serialise per account; rate limit | `CHECK` backstop | retry deadlock victims |
| Redis down | cache and limiter errors | client errors, metric | local sliding-window limiter, read from DB | Redis holds no financial truth | automatic on reconnect |

Retries use exponential backoff with jitter. Only these are retried automatically: status checks, voids, outbox publishing, consumer processing, DB deadlock victims, and charges classified `NOT_SENT` or `REJECTED`.
