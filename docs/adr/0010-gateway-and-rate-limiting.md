# ADR-0010: Apache at the edge, rate limiting in the application

**Status:** accepted

**Decision.** Apache HTTP Server proxies and sets security headers and body limits. Rate limiting lives in core, where the authenticated user is known, using Redis with an in-process sliding-window fallback.

**Alternatives.** Spring Cloud Gateway (another JVM and hop for one backend); Apache-only limiting (per IP, not per user).

**Consequences.** Rejected requests still reach the application. During a Redis outage the limit applies per instance, not globally.
