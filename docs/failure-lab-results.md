# Failure lab results

Written by `scripts/failure_lab.py` on 2026-12-10 22:58. 9 of 9 experiments passed. One run on one laptop with fake money.

## Duplicate requests: passed

- 20 identical requests at once, HTTP answers: {200: 19, 202: 1}
- PASS: exactly one payment was created
- 1 payments: 1 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 1 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## High concurrency: passed

- 40 payments at once from a wallet that can afford 10, HTTP answers: {202: 40}
- all accepted payments finished within 2s
- recorded as FAILED for insufficient funds: 30
- PASS: the wallet was not overspent (10 succeeded)
- 40 payments: 30 FAILED, 10 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 10 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## All banks down: passed

- all banks down for 8s: 3 of 3 payments still waiting, Rs 375 on hold
- PASS: payments waited with the money held, not lost
- banks restored; all finished after 6s
- 3 payments: 3 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 3 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## Banks answer too late: passed

- banks charge but answer too late; all finished after 8s
- 3 charges got no answer and were settled by asking the bank
- PASS: no payment was charged at two banks
- 3 payments: 3 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 3 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## Application killed mid-payment: passed

- app killed while payments were: {'PENDING': 4, 'PROCESSING': 1}
- app restarted; all finished 9s after it was healthy
- attempts recovered after their worker died: 1
- PASS: the crash really did interrupt a payment, so recovery was exercised
- PASS: all 5 payments survived the crash
- 5 payments: 5 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 5 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## Redis down: passed

- time to accept a payment, average of 5: 140 ms with Redis, 278 ms without
- PASS: the in-memory limiter took over (5 times)
- 10 payments: 10 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 10 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## Kafka down: passed

- Kafka stopped: all 5 payments still finished, after 4s
- PASS: events waited in the database (20 unpublished)
- Kafka restarted: backlog published within 22s
- notifications caught up in 1s
- PASS: exactly one notification per payment
- 5 payments: 5 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 5 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## Notification service killed: passed

- PASS: payments finished with the notification service dead
- notifications caught up in 41s
- PASS: exactly one notification per payment
- 5 payments: 5 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 5 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong

## Database down: passed

- HTTP answers before the database stopped: [202, 202, 202], while it was down: [503, 503, 503]
- PASS: no payment was accepted without a database
- PASS: the refusal said 503, try again later
- client resends all 6 requests with the same keys: [200, 200, 200, 202, 202, 202]
- PASS: exactly 6 payments exist: nothing lost, nothing doubled
- 6 payments: 6 SUCCESS
- PASS: every payment reached SUCCESS or FAILED
- PASS: no money left on hold
- PASS: balances match 6 successful payments exactly
- PASS: one ledger entry per successful payment, plus the funding
- PASS: reconciliation finds nothing wrong
