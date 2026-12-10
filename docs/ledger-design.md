# Ledger design

## Model

* A **journal** (`ledger_transactions`) is one business event: `FUNDING`, `CAPTURE`, `REFUND`, `REVERSAL`.
* A journal has two or more **entries**, each a positive integer amount in minor units with a side.
* One currency per journal. Sum of debits equals sum of credits.
* Entries are never changed. A correction is a new journal.

Balance of an account: for a credit-normal account (wallets), `credits - debits`; for a debit-normal account (system cash), `debits - credits`.

## Worked example

| Step | Journal | cash (DR-normal) | customer | merchant | customer held |
|---|---|---|---|---|---|
| fund 1000 | DR cash, CR customer | 1000 | 1000 | 0 | 0 |
| accept payment 300 | none | 1000 | 1000 | 0 | 300 |
| capture | DR customer, CR merchant | 1000 | 700 | 300 | 0 |
| refund | DR merchant, CR customer | 1000 | 1000 | 0 | 0 |

At every row, `cash = customer + merchant` (assets equal liabilities).

## Holds

A hold is a reservation, not a money movement, so it lives on the balance row and the payment (`hold_active`), not in the ledger. A failed payment therefore leaves **no** ledger entries. Reconciliation checks that each account's `held_minor` equals the sum of its payments with `hold_active`.

## Posting procedure (inside the caller's transaction)

1. Build a `Journal` (rejects unbalanced input).
2. Lock affected `account_balances` rows in ascending account id.
3. Apply each entry to its `BalanceState` (rejects overdraft).
4. Insert the journal and entries; update balances.
5. Insert the `LedgerEntryCreated` outbox row.

## Verification queries

```sql
-- unbalanced journals (must return nothing)
SELECT ledger_transaction_id FROM ledger_entries
GROUP BY ledger_transaction_id
HAVING SUM(CASE side WHEN 'DEBIT' THEN amount_minor ELSE -amount_minor END) <> 0;

-- projection drift (must return nothing)
SELECT a.id FROM accounts a
JOIN account_balances b ON b.account_id = a.id
LEFT JOIN ledger_entries e ON e.account_id = a.id
GROUP BY a.id, a.normal_side, b.posted_minor
HAVING b.posted_minor <> COALESCE(SUM(CASE WHEN e.side = a.normal_side THEN e.amount_minor ELSE -e.amount_minor END), 0);
```

## Reconciliation checks

| Finding | Rule |
|---|---|
| `MISSING_LEDGER_ENTRY` | payment `SUCCESS`, `REFUNDED` or `REVERSED` without a `CAPTURE`; `REFUNDED` without `REFUND` |
| `UNEXPECTED_LEDGER_ENTRY` | any journal for an unfinished or `FAILED` payment |
| `DUPLICATE_ENTRY` | one account posted twice on the same side of a journal (a second journal of a kind is blocked by a unique key) |
| `AMOUNT_MISMATCH` | payment, journal and settlement amounts differ |
| `STATUS_MISMATCH` | provider settled something we consider failed, or the reverse |
| `MISSING_SETTLEMENT` | success completed before the bank was asked, with no record there |
| `UNKNOWN_SETTLEMENT` | the bank reports a charge we never sent |
| `UNBALANCED_JOURNAL`, `BALANCE_DRIFT`, `ORPHAN_HOLD` | queries above and the hold rule |
| `PROVIDER_SKIPPED` | a bank did not answer; not counted as a mismatch |

Reconciliation **reports**; it does not repair. A tool for audited corrective journals is not built.

**Limits.** Each run scans all payments, which suits a simulation but not a large ledger. The simulated banks keep records in memory: after a simulator restart, successes never imported before show as `MISSING_SETTLEMENT`.
