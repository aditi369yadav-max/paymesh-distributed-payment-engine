# ADR-0009: AI is separate, read-only and optional

**Status:** accepted

**Decision.** Sentinel is its own service with no PayMesh credential and no data-store network. It reads Prometheus and a read-only copy of the application log. Alerts come from rules and statistics; an LLM only explains.

**Alternatives.** Embed AI in core (couples availability and latency to an external API); give it a database read replica (richer queries, much larger blast radius).

**Consequences.** Sentinel can only see what metrics and logs expose. An earlier draft also gave it an `OBSERVER` login for the ops APIs; the metrics already carry that information, so no login was created and there is no password to leak. See [sentinel.md](../sentinel.md).
