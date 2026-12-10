# Failure recovery and fault tolerance

> The tables below describe the **design**. What actually happened when each part was broken is in `failure-lab-results.md`, written by `python scripts/failure_lab.py`.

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
| Application killed | the call in progress is abandoned | lease on `PROCESSING` expires | mark `UNKNOWN`, ask the bank | hold stays until the bank answers | restart picks up due payments |
| Duplicate request | same key again | unique key | return original | one debit | none needed |
| DB connection lost | transactions abort | pool errors, health `DOWN` | reject new payments (503) | atomic rollback; if lost after the bank call, payment stays `PROCESSING` | lease expiry, verify |
| High concurrency | lock waits, pool pressure | latency, pool metrics | row locks serialise per account; rate limit | `CHECK` backstop | retry deadlock victims |
| Redis down | limiter errors | client errors, metric | local sliding-window limiter | Redis holds no financial truth | automatic on reconnect |

Retries use exponential backoff with jitter. Only these are retried automatically: status checks, voids, outbox publishing, consumer processing, DB deadlock victims, and charges classified `NOT_SENT` or `REJECTED`.
