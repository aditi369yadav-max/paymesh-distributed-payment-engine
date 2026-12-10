# PayMesh Sentinel: read-only AI operations assistant

Code in `sentinel/`. Optional. Nothing in the payment path calls it.

## Architecture

```mermaid
flowchart LR
    prom[(Prometheus)] --> col[Collectors]
    logs[/application log<br/>read-only volume/] --> col
    col --> det[Detectors<br/>rules + statistics]
    det --> ev[Evidence<br/>ids with measured values]
    ev --> tpl[Template summary]
    ev -.if API key.-> red[Redaction] -.-> llm([LLM]) -.-> val[Validator]
    tpl --> api[FastAPI]
    val --> api
    api --> op([Operator])
```

## Run it

```
docker compose --profile sentinel up -d --build
```

Open http://localhost:8095. `GET /report` returns the same as JSON, `POST /ask` takes `{"question": "..."}`. Add `--profile monitoring` for Grafana as well.

Set `ANTHROPIC_API_KEY` in `.env` to have a model reword findings. Without it nothing leaves your machine.

## Data flow

1. On each request Sentinel queries Prometheus and reads the last 15 minutes of errors and warnings from the log.
2. **Detectors raise alerts, not the LLM.**
   * Rules with fixed thresholds: application down, unhealthy bank, open circuit, bank error rate, payment and `UNKNOWN` backlog, unpublished events, consumer lag, reconciliation mismatches, and database or other errors logged in the last 2 minutes.
   * Statistics: robust z-score (median and MAD) over the last hour for latency spikes (needs 10 minutes of history).
   * scikit-learn `IsolationForest` for unusual traffic, labelled *advisory* (needs 20 minutes of history).
3. Each alert has an id and states the values it rests on. A check that cannot run is reported, and the status is then `unknown`, never `ok`.
4. Possible causes and the summary come from fixed rules, optionally rephrased and correlated by an LLM.

## Features

Failure analysis, anomaly detection, provider health, latency spikes, consumer lag, root-cause assistance, natural-language queries, incident summaries.

Natural-language queries are matched by keyword to a **fixed list of intents**. Nothing typed by anyone, or written by a model, is executed as PromQL or SQL.

## Preventing invented metrics and causes

* The model sees only the evidence and the question.
* Output is structured: every claim cites evidence ids.
* The validator rejects unknown ids and any number not present in the cited evidence, then falls back to the template.
* Causes are phrased as hypotheses with supporting evidence; "insufficient evidence" is a valid answer.

## Security

| Control | Detail |
|---|---|
| No write path | holds no PayMesh login or token, so it cannot call any protected operation |
| No data-store access | only on the `ops` network, with core and Prometheus; no DB, Kafka or Redis credentials |
| No tools for the model | it returns text; nothing it says is executed |
| Prompt injection | log text is untrusted input, delimited, truncated, and can at worst change wording |
| Data minimisation | emails, UUIDs, tokens and password-like values redacted from log text and questions |
| Secrets | LLM key from environment only |

## Limitations

* Thresholds are fixed numbers chosen for this simulator, not tuned on production traffic.
* Questions are matched by keyword; unusual phrasing is refused or misread.
* The network split does not stop Sentinel calling core's public endpoints, such as registration.
* The model path is tested against a fake API only, not with a real key.
* Correlation is not causation; summaries are leads for a human.
* Statistical detectors need a warm-up window and will raise false positives after real traffic shifts.
* Anomaly detection trained on simulated traffic says nothing about real fraud. This is **not** a fraud system.
* The validator catches invented numbers, not every wrong inference.
* Without an API key there is no free-form explanation, only templates and fixed queries.
