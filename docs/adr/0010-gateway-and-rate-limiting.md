# ADR-0010: Apache at the edge, rate limiting in the application

**Status:** accepted

**Decision.** Apache HTTP Server proxies and sets security headers and body limits. Rate limiting lives in core, where the authenticated user is known, using Redis with an in-process sliding-window fallback.

**Alternatives.** Spring Cloud Gateway (another JVM and hop for one backend); Apache-only limiting (per IP, not per user).

**Consequences.** Rejected requests still reach the application. During a Redis outage the limit applies per instance, not globally.

**Caching.** Redis is not used as a data cache. Balances must never be cached, and the only other hot read, three rows of provider configuration, is as cheap from MySQL as from Redis. Add a cache when a measurement shows one is needed.

**Metrics.** `/actuator/prometheus` needs no login so Prometheus can scrape it on the private network. Apache refuses it, and core's own port is published on localhost only.
