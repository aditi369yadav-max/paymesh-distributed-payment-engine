# Load test results

Written by `load/run.py`, exactly as measured. A laptop's numbers describe that laptop, not production. Per-user rate limits were raised.

## normal, 20 users, 31s (2026-12-10 23:16)

- commit f0d7ae4; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 425, 13.9/s, 0 errors
- time to accept (ms): p50 70, p95 200, p99 300
- payments finished during the load: 85, 2.8/s
- still waiting when the load stopped: 340; queue emptied in 176s
- payments: 28 FAILED, 397 SUCCESS
- time from accepted to finished (s): p50 63.4, p95 167.6, p99 174.5
- money checks: all passed

## normal, 20 users, 30s (2026-12-10 23:21)

- commit f0d7ae4; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 403, 13.2/s, 0 errors
- time to accept (ms): p50 40, p95 100, p99 160
- payments finished during the load: 66, 2.2/s
- still waiting when the load stopped: 337; queue emptied in 129s
- payments: 20 FAILED, 383 SUCCESS
- time from accepted to finished (s): p50 66.1, p95 126.1, p99 128.7
- money checks: all passed

## normal, 20 users, 30s (2026-12-10 23:37)

- commit 37886f8; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 396, 13.0/s, 0 errors
- time to accept (ms): p50 63, p95 330, p99 570
- payments finished during the load: 395, 13.0/s
- still waiting when the load stopped: 1; queue emptied in 2s
- payments: 27 FAILED, 369 SUCCESS
- time from accepted to finished (s): p50 0.4, p95 1.6, p99 3.0
- money checks: all passed

## normal, 100 users, 61s (2026-12-10 23:39)

- commit 37886f8; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 3488, 57.4/s, 0 errors
- time to accept (ms): p50 99, p95 450, p99 770
- payments finished during the load: 827, 13.6/s
- still waiting when the load stopped: 2657; queue emptied in 104s
- payments: 171 FAILED, 3317 SUCCESS
- time from accepted to finished (s): p50 63.7, p95 99.8, p99 102.9
- money checks: all passed

## duplicates, 100 users, 31s (2026-12-10 23:43)

- commit 37886f8; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 3314, 107.5/s, 0 errors
- time to accept (ms): p50 130, p95 630, p99 1000
- payments finished during the load: 365, 11.8/s
- still waiting when the load stopped: 1289; queue emptied in 57s
- payments: 45 FAILED, 1612 SUCCESS
- time from accepted to finished (s): p50 34.0, p95 55.5, p99 56.4
- money checks: all passed

## bank-down, 100 users, 31s (2026-12-10 23:45)

- commit 37886f8; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 1783, 58.0/s, 0 errors
- time to accept (ms): p50 67, p95 190, p99 370
- payments finished during the load: 447, 14.5/s
- still waiting when the load stopped: 1335; queue emptied in 66s
- payments: 137 FAILED, 1646 SUCCESS
- time from accepted to finished (s): p50 35.9, p95 64.0, p99 65.5
- money checks: all passed

## normal, 100 users, 61s (2026-12-10 23:55)

- commit 56e292a; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 2613, 42.8/s, 1 errors
- time to accept (ms): p50 370, p95 2000, p99 3200
- payments finished during the load: 364, 6.0/s
- still waiting when the load stopped: 2243; queue emptied in 94s
- payments: 241 FAILED, 2371 SUCCESS
- time from accepted to finished (s): p50 65.1, p95 89.9, p99 118.6
- inside the app, average ms: picking the next payment 53, one execution step 355, one bank call 166
- money checks: all passed

## normal, 20 users, 30s (2026-12-11 00:19)

- commit ab9e4a4; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 402, 13.2/s, 0 errors
- time to accept (ms): p50 60, p95 250, p99 450
- payments finished during the load: 402, 13.2/s
- still waiting when the load stopped: 0; queue emptied in 0s
- payments: 19 FAILED, 383 SUCCESS
- time from accepted to finished (s): p50 0.5, p95 1.1, p99 1.9
- inside the app, average ms: one pick of the queue 33, one execution step 423, one bank call 288; payments per pick: 2.2
- money checks: all passed

## normal, 100 users, 61s (2026-12-11 00:20)

- commit ab9e4a4; Windows, 8 logical CPUs; Docker has 8 CPUs, 3747844096 bytes of memory; load generator on the same machine
- create requests: 3546, 58.2/s, 0 errors
- time to accept (ms): p50 130, p95 530, p99 860
- payments finished during the load: 1505, 24.7/s
- still waiting when the load stopped: 2036; queue emptied in 50s
- payments: 95 FAILED, 3451 SUCCESS
- time from accepted to finished (s): p50 35.3, p95 47.4, p99 60.0
- inside the app, average ms: one pick of the queue 53, one execution step 331, one bank call 167; payments per pick: 5.5
- money checks: all passed

