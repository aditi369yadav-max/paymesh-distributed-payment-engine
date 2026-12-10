# ADR-0006: MySQL work queue drives payment execution

**Status:** accepted

**Alternatives.** Call the bank inside the HTTP request (holds client threads, loses work on crash); publish a command to Kafka and execute in a consumer (scales well, but adds a broker dependency to the money path and redelivery handling); workers claim due rows from `payment_transactions` with `SKIP LOCKED`.

**Decision.** The third. After commit the API may nudge a local worker for low latency; polling is the safety net.

An in-memory priority queue holds the next due retry times so workers can sleep precisely. It is a hint: the database claim decides.

**Consequences.** Payments work with Kafka down. Polling adds database load and caps throughput below a log-based design; load tests will show where.
