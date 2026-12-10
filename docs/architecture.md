# PayMesh: High-Level Design

> Simulation platform. No real banks, credentials or money.
> This document describes the **target** design. See [implementation-plan.md](implementation-plan.md) for what is built today.

## 1. Requirements that shape the design

| Requirement | Design consequence |
|---|---|
| A request sent N times debits at most once | Idempotency record and payment are written in one DB transaction, guarded by a unique key |
| Concurrent transfers cannot overspend | Funds are reserved under a row lock; a `CHECK` constraint backs it up |
| Debits always equal credits | Ledger is append-only; journals are validated before insert and re-verified by reconciliation |
| A timeout never causes a blind retry | Explicit `UNKNOWN` state; verify, then fence (void), then fail over |
| Events are not lost when Kafka is down | Transactional outbox in MySQL |
| The money path survives Redis, Kafka or AI outages | None of them is a source of truth or a dependency of execution |

## 2. System context and containers

```mermaid
flowchart LR
    client([API client / Dashboard]) --> gw[Apache HTTP Server<br/>reverse proxy]
    gw --> core[paymesh-core<br/>modular monolith]
    core --> mysql[(MySQL 8<br/>source of truth)]
    core -.-> redis[(Redis<br/>rate limits, cache)]
    core --> sim[provider-simulator<br/>Alpha / Beta / Gamma]
    core -- outbox relay --> kafka[[Kafka]]
    kafka --> notif[notification-service]
    prom[Prometheus] --> core
    prom --> sim
    prom --> notif
    prom --> kexp[kafka-exporter]
    kexp --> kafka
    grafana[Grafana] --> prom
    sentinel[PayMesh Sentinel<br/>read-only] --> prom
    core -. log file, read-only .-> sentinel
    sentinel -.optional.-> llm([LLM API])
```

## 3. Component architecture (inside paymesh-core)

```mermaid
flowchart TB
    subgraph web[Web layer]
        sec[Security filters: JWT, RBAC, rate limit]
        api[REST controllers]
    end
    subgraph modules[Business modules]
        auth[auth]
        account[account]
        payment[payment]
        routing[routing]
        ledger[ledger]
        recon[reconciliation]
        sim[simulation control]
    end
    subgraph platform[Platform]
        idem[idempotency]
        outbox[outbox relay]
        audit[audit]
    end
    domain[paymesh-domain: pure Java, no framework]

    sec --> api
    api --> auth & account & payment & routing & recon & sim
    payment --> idem
    payment --> account
    payment --> ledger
    payment --> routing
    payment --> outbox
    ledger --> account
    recon -->|read| payment
    recon -->|read| ledger
    account --> audit
    payment --> audit
    modules --> domain
```

Module rules (enforced with ArchUnit once the Spring module exists):

1. A module is used only through its public service interface; no reaching into another module's repositories.
2. Only `ledger` writes ledger tables. Only `account` writes balances.
3. `paymesh-domain` imports nothing but the JDK.

## 4. Service boundaries

The brief names eight logical services. They map to deployables like this:

| Logical service | Deployable | Why |
|---|---|---|
| API Gateway | Apache + core security filters | A custom gateway service would add a hop and no capability |
| Payment, Routing, Account, Ledger, Reconciliation | `paymesh-core` | Payment, balance and ledger changes must commit atomically |
| Provider Simulator | `provider-simulator` | Stands in for an external bank; a real network boundary is what makes timeouts and ambiguous outcomes real |
| Notification | `notification-service` | Non-critical consumer that may crash or lag without affecting payments |
| Sentinel (AI) | `sentinel` (Python) | Different runtime, different trust level, optional |

Trade-offs of the monolith are recorded in [ADR-0001](adr/0001-modular-monolith.md).

## 5. Deployment architecture

```mermaid
flowchart TB
    user([Browser / Locust])
    subgraph host[Docker Compose on one machine]
        subgraph default[default network]
            apache[apache]
            mysql[(mysql, volume)]
            redis[(redis)]
            kafka[[kafka]]
            sim[provider-simulator]
            notif[notification-service]
            kexp[kafka-exporter]
            graf[grafana]
        end
        subgraph both[on both networks]
            core[paymesh-core]
            prom[prometheus]
        end
        subgraph ops[ops network]
            sentinel[sentinel]
        end
    end
    user --> apache --> core
    core --> mysql & redis & kafka & sim
    notif --> kafka & mysql
    core -. log file, read-only volume .-> sentinel
    sentinel --> prom
    prom --> core & kexp
    graf --> prom
```

Published ports are bound to 127.0.0.1 only: Apache 8088, core 8080, MySQL 3306, and with the optional profiles Grafana 3000, Prometheus 9090 and Sentinel 8095. `sentinel` is only on the `ops` network, so it cannot reach MySQL, Redis, Kafka or the banks. It sits behind a Compose profile and is off by default.

## 6. Money model

Customer and merchant wallets are **liabilities** of the platform (credit-normal): a debit lowers them, a credit raises them.

| Event | Ledger journal | Balance effect |
|---|---|---|
| Simulated funding | DR system cash, CR wallet | wallet posted up |
| Payment accepted | none | payer `held` up |
| Payment succeeds | DR payer, CR payee (`CAPTURE`) | hold released, posted moves |
| Payment fails | none | hold released |
| Refund | DR payee, CR payer (`REFUND`) | posted moves back |
| Provider reverses a settled payment | DR payee, CR payer (`REVERSAL`) | posted moves back |

`available = posted - held`. See [ledger-design.md](ledger-design.md).

## 7. Scaling path (not built, and why)

`paymesh-core` is stateless apart from MySQL, so it can run as several instances: workers claim rows with `SKIP LOCKED` and balances are locked in the database. The first bottlenecks would be hot accounts (a popular merchant row) and the outbox relay. Likely next steps would be batched merchant crediting and CDC for the outbox. Neither is justified before load tests show it.
