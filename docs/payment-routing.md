# Payment routing

## Pipeline

```mermaid
flowchart LR
    all[All providers] --> f{eligible?<br/>enabled, healthy,<br/>circuit closed,<br/>amount within limits,<br/>not already tried}
    f --> s[strategy orders them]
    s --> first[first = primary<br/>rest = failover order]
    f -->|none| wait[stay PENDING with backoff,<br/>then FAILED]
```

## Strategies

| Strategy | Order | Good for | Weakness |
|---|---|---|---|
| `ROUND_ROBIN` | rotate | even spread | ignores quality |
| `LOWEST_LATENCY` | ascending average latency | user experience | herds onto one provider |
| `HIGHEST_SUCCESS_RATE` | descending success rate | conversion | losers get no traffic, so their stats go stale |
| `WEIGHTED` | random pick by weight, rest by weight | commercial splits, canaries | static |
| `HEALTH_BASED` | score = successRate x 1000 / (1000 + latencyMs) | balances both | the formula is a judgement call |

Metrics are rolling-window observations made by core, **not** the simulator's configured values; core must not know how the bank is configured.

## Failover rules

| Attempt outcome | Meaning | Action |
|---|---|---|
| `SUCCESS` | provider confirmed | capture |
| `DECLINED` | the payment itself was refused | fail, do not shop it around |
| `REJECTED` | provider says it did not process (maintenance, its own limit) | next provider |
| `NOT_SENT` | request provably never left (connect refused, circuit open) | next provider |
| `UNKNOWN` | timeout after send, 5xx, dropped connection | verify, never resend elsewhere until voided |

Attempts per payment are capped (default 3).

## Provider simulator

Each of Alpha, Beta, Gamma is configurable for success rate, mean latency, timeout probability, failure probability, availability and amount limits. It offers `charge`, `status` and `void`; a settlement report comes with reconciliation. `charge` is idempotent on the provider reference, and a voided reference is never processed. Failures can be injected as `DOWN` (refuses new charges), `TIMEOUT` (processes, answers too late) or `ERROR` (fails without processing).

**Limitations.** The simulator keeps charges in memory, so restarting it forgets them. Routing statistics, circuit state and the chosen strategy are per core instance and reset on restart.
