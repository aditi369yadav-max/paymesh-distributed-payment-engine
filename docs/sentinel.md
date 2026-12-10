# PayMesh Sentinel: read-only AI operations assistant

Built **after** the core platform (Phase 10). Optional. Nothing in the payment path calls it.

## Architecture

```mermaid
flowchart LR
    prom[(Prometheus)] --> col[Collectors]
    core[core GET ops APIs<br/>role OBSERVER] --> col
    logs[/redacted JSON logs/] --> col
    col --> det[Detectors<br/>rules + statistics]
    det --> ev[Evidence bundle<br/>ids, values, time ranges]
    ev --> tpl[Template summary]
    ev -.if API key.-> red[Redaction] -.-> llm([LLM]) -.-> val[Validator]
    tpl --> api[FastAPI]
    val --> api
    api --> op([Operator])
```

## Data flow

1. Collectors pull metrics, provider health and log excerpts on a schedule.
2. **Detectors raise alerts, not the LLM.**
   * Rules: error rate, open circuit, `UNKNOWN` backlog, consumer lag growth.
   * Statistics: robust z-score (median and MAD) over a rolling window for latency spikes.
   * scikit-learn `IsolationForest` for unusual transaction patterns, labelled *advisory*.
3. Each alert carries an evidence bundle.
4. The summary is a deterministic template, optionally rephrased and correlated by an LLM.

## Features

Failure analysis, anomaly detection, provider health, latency spikes, consumer lag, root-cause assistance, natural-language queries, incident summaries.

Natural-language queries map to a **fixed list of read-only query intents** with validated parameters. The model never writes PromQL or SQL that gets executed.

## Preventing invented metrics and causes

* The model sees only the evidence bundle.
* Output is structured: every claim cites evidence ids.
* The validator rejects unknown ids and any number not present in the cited evidence, then falls back to the template.
* Causes are phrased as hypotheses with supporting evidence; "insufficient evidence" is a valid answer.

## Security

| Control | Detail |
|---|---|
| No write path | `OBSERVER` JWT is allowed GET only, enforced and tested in core |
| No data-store access | not on the Docker data network; no DB, Kafka or Redis credentials |
| No tools for the model | it returns text; nothing it says is executed |
| Prompt injection | log text is untrusted input, delimited, truncated, and can at worst change wording |
| Data minimisation | emails, account ids and tokens redacted before any external call |
| Secrets | LLM key from environment only |

## Limitations

* Correlation is not causation; summaries are leads for a human.
* Statistical detectors need a warm-up window and will raise false positives after real traffic shifts.
* Anomaly detection trained on simulated traffic says nothing about real fraud. This is **not** a fraud system.
* The validator catches invented numbers, not every wrong inference.
* Without an API key there is no free-form explanation, only templates and fixed queries.
