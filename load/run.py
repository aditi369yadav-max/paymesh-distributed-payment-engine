#!/usr/bin/env python3
"""python load/run.py USERS SECONDS [normal|duplicates|bank-down]"""
import os
import pathlib
import subprocess
import sys

if len(sys.argv) < 3:
    sys.exit(__doc__)
users, seconds = int(sys.argv[1]), int(sys.argv[2])
scenario = sys.argv[3] if len(sys.argv) > 3 else "normal"
if scenario not in ("normal", "duplicates", "bank-down"):
    sys.exit(__doc__)

command = [sys.executable, "-m", "locust", "-f", str(pathlib.Path(__file__).with_name("locustfile.py")),
           "--headless", "--only-summary", "--host", "http://127.0.0.1:8080",
           "-u", str(users), "-r", str(max(10, users // 10)), "-t", f"{seconds}s", "--stop-timeout", "10"]
sys.exit(subprocess.call(command, env={**os.environ, "PAYMESH_SCENARIO": scenario}))
