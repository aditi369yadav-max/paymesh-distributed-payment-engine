# Kafka design

## Event flow

```mermaid
flowchart LR
    tx[Business transaction] -->|same commit| ob[(outbox_events)]
    ob --> relay[Outbox relay<br/>SKIP LOCKED batches]
    relay -->|acks=all, idempotent producer| tp[[paymesh.payments.v1]]
    relay --> tl[[paymesh.ledger.v1]]
    tp --> n[group: notification]
    n -->|retries exhausted| dlt[[paymesh.payments.v1.DLT]]
    n --> pe[(processed_events + notifications)]
```

**Built today:** the relay, both topics, the notification consumer and its dead-letter topic. `paymesh.ledger.v1` has no consumer yet, and `PaymentReconciled` arrives with reconciliation. The notification service shares core's MySQL, and the local broker has no volume.

## Topics

| Topic | Events | Key | Partitions |
|---|---|---|---|
| `paymesh.payments.v1` | PaymentCreated, PaymentProcessing, PaymentSucceeded, PaymentFailed | payment id | 6 |
| `paymesh.ledger.v1` | LedgerEntryCreated | payment id (or journal id for funding) | 6 |
| `paymesh.reconciliation.v1` | PaymentReconciled | payment id | 3 |
| `<topic>.DLT` | poisoned records | original | same |

Keying by payment id keeps one payment's events in one partition. Ordering across topics is not guaranteed, and several relay instances could reorder one payment's events, so each event carries the payment `version` and consumers ignore older ones.

Envelope: `eventId`, `eventType`, `aggregateId`, `aggregateVersion`, `occurredAt`, `payload`.

## Delivery semantics

* **Producer to Kafka: at least once.** The relay can crash after Kafka acknowledges but before it marks the row published, and then publishes again.
* **Consumer: at least once**, offsets committed after processing.
* **Effect: once**, because each consumer inserts `(group, eventId)` into `processed_events` in the same transaction as its database side effect.

### Why Kafka alone cannot give exactly-once payments

Kafka transactions cover reads and writes **inside Kafka**. They cannot commit a MySQL row atomically with a topic write, and they cannot roll back an HTTP call to a bank. Those need the outbox (DB to Kafka), consumer de-duplication (Kafka to DB), and provider idempotency plus status verification (us to bank).

An external side effect such as sending an email is still at-least-once unless the receiving system de-duplicates.

## Retries and DLT

Spring Kafka `DefaultErrorHandler` retries after 1, 2, 4, 8 and 16 seconds, then parks the record. Unreadable events go straight to the DLT. There is no replay tool yet. A database outage longer than the retries therefore parks events that need replaying by hand.

Payment **execution** does not go through Kafka ([ADR-0006](adr/0006-db-work-queue.md)), so a broker outage delays notifications but not money.
