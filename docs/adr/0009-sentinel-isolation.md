# ADR-0009: AI is separate, read-only and optional

**Status:** accepted

**Decision.** Sentinel is its own service with GET-only access and no data-store network or credentials. Alerts come from rules and statistics; an LLM only explains.

**Alternatives.** Embed AI in core (couples availability and latency to an external API); give it a database read replica (richer queries, much larger blast radius).

**Consequences.** Sentinel can only see what metrics, logs and ops APIs expose. See [sentinel.md](../sentinel.md).
