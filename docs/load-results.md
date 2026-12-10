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

