# ADR-0002: Integer minor units for money

**Status:** accepted

**Alternatives.** `double` (rounding errors, ruled out); `DECIMAL(19,4)` with `BigDecimal` (flexible, but scale and rounding must be handled everywhere); `BIGINT` minor units with `long`.

**Decision.** `BIGINT` minor units plus ISO currency code. Arithmetic uses `Math.addExact` / `subtractExact`, so overflow throws.

**Consequences.** Exact and simple. FX, interest or fractional fees would need an explicit rounding policy and probably `BigDecimal` at the calculation edge.
