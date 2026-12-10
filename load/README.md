# Load tests

```
pip install locust
```

The normal limits (20 logins and 120 payments a minute) would stop the test, so raise them for this
terminal only, and restart the app. In Windows Command Prompt:

```
set AUTH_RATE_LIMIT=100000
set PAYMENT_RATE_LIMIT=1000000
docker compose up -d --build
python load/run.py 20 30
```

Arguments: users, seconds, and optionally `duplicates` or `bank-down`. Reports are appended to
`docs/load-results.md`. Close the terminal and run `docker compose up -d` to restore the limits.
