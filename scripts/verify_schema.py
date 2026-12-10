#!/usr/bin/env python3
"""Apply the migrations to an EMPTY scratch database and check that its guards hold.

Connection comes from DB_HOST, DB_PORT, DB_USER, DB_PASSWORD, DB_NAME.
The database must exist and be empty. Requires: pip install pymysql
"""
import os
import pathlib
import re
import sys
import threading

import pymysql

MIGRATIONS = pathlib.Path(__file__).resolve().parent.parent / "paymesh-core/src/main/resources/db/migration"


def connect():
    return pymysql.connect(
        host=os.environ.get("DB_HOST", "127.0.0.1"),
        port=int(os.environ.get("DB_PORT", "3306")),
        user=os.environ["DB_USER"],
        password=os.environ["DB_PASSWORD"],
        database=os.environ["DB_NAME"],
        autocommit=True,
    )


def migrate(conn):
    files = sorted(MIGRATIONS.glob("V*.sql"), key=lambda p: int(re.match(r"V(\d+)", p.name).group(1)))
    with conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()")
        if cur.fetchone()[0]:
            sys.exit("refusing to run: the target database is not empty")
        for path in files:
            sql = re.sub(r"--[^\n]*", "", path.read_text())
            # Safe here because no migration has a semicolon inside a statement.
            for statement in filter(None, (s.strip() for s in sql.split(";"))):
                cur.execute(statement)
            print(f"applied {path.name}")


FAILURES = []


def check(name, ok):
    print(("PASS " if ok else "FAIL ") + name)
    if not ok:
        FAILURES.append(name)


def run(conn, sql, args=None):
    with conn.cursor() as cur:
        cur.execute(sql, args)
        return cur.fetchall()


def rejected(conn, name, sql, args=None):
    try:
        run(conn, sql, args)
        check(name, False)
    except pymysql.MySQLError:
        check(name, True)


def seed(conn):
    run(conn, "INSERT INTO users(public_id,email,password_hash,role) VALUES (UUID(),'a@example.test','x','CUSTOMER')")
    for n, kind in ((2, "CUSTOMER_WALLET"), (3, "MERCHANT")):
        run(conn, "INSERT INTO accounts(id,public_id,owner_user_id,type,currency,normal_side) "
                  "VALUES (%s,UUID(),1,%s,'INR','CREDIT')", (n, kind))
        run(conn, "INSERT INTO account_balances(account_id,allow_negative) VALUES (%s,FALSE)", (n,))
    run(conn, "UPDATE account_balances SET posted_minor = 1000 WHERE account_id = 2")


def payment_sql(public_id, status, hold):
    return ("INSERT INTO payment_transactions(public_id,user_id,payer_account_id,payee_account_id,"
            f"amount_minor,currency,status,hold_active) VALUES ('{public_id}',1,2,3,100,'INR','{status}',{hold})")


def guards(conn):
    rejected(conn, "overdraft rejected", "UPDATE account_balances SET held_minor = 1001 WHERE account_id = 2")
    rejected(conn, "negative hold rejected", "UPDATE account_balances SET held_minor = -1 WHERE account_id = 2")
    rejected(conn, "balance cannot claim allow_negative the account lacks",
             "UPDATE account_balances SET allow_negative = TRUE WHERE account_id = 2")

    journal = ("INSERT INTO ledger_transactions(public_id,kind,reference_type,reference_id,currency) "
               "VALUES (UUID(),%s,'PAYMENT','p1','INR')")
    run(conn, journal, ("CAPTURE",))
    rejected(conn, "second capture of one payment rejected", journal, ("CAPTURE",))
    run(conn, journal, ("REFUND",))
    rejected(conn, "reversal after refund rejected", journal, ("REVERSAL",))
    run(conn, "INSERT INTO ledger_entries(ledger_transaction_id,line_no,account_id,side,amount_minor) "
              "VALUES (1,1,2,'DEBIT',100)")
    rejected(conn, "zero-amount entry rejected",
             "INSERT INTO ledger_entries(ledger_transaction_id,line_no,account_id,side,amount_minor) "
             "VALUES (1,2,3,'CREDIT',0)")
    rejected(conn, "ledger entry update rejected", "UPDATE ledger_entries SET amount_minor = 1 WHERE id = 1")
    rejected(conn, "ledger entry delete rejected", "DELETE FROM ledger_entries WHERE id = 1")
    rejected(conn, "journal update rejected", "UPDATE ledger_transactions SET kind = 'FUNDING' WHERE id = 1")

    run(conn, payment_sql("pay-1", "PROCESSING", "TRUE"))
    rejected(conn, "terminal payment cannot keep a hold", payment_sql("pay-2", "FAILED", "TRUE"))
    attempt = ("INSERT INTO payment_attempts(payment_id,attempt_no,provider_id,provider_reference,outcome) "
               "VALUES (1,%s,1,%s,%s)")
    run(conn, attempt, (1, "r1", "UNKNOWN"))
    rejected(conn, "second live attempt rejected", attempt, (2, "r2", "IN_FLIGHT"))
    run(conn, "UPDATE payment_attempts SET outcome = 'VOIDED' WHERE provider_reference = 'r1'")
    run(conn, attempt, (2, "r2", "SUCCESS"))
    rejected(conn, "second successful attempt rejected", attempt, (3, "r3", "SUCCESS"))

    idem = ("INSERT INTO idempotency_records(user_id,operation,idem_key,request_hash,resource_id) "
            "VALUES (1,'CREATE_PAYMENT',%s,REPEAT('a',64),UUID())")
    run(conn, idem, ("Key-1",))
    rejected(conn, "duplicate idempotency key rejected", idem, ("Key-1",))
    run(conn, idem, ("key-1",))
    check("idempotency keys are case-sensitive", True)


def hold_worker(amount, barrier, results):
    """The hold statement sequence the application will use."""
    conn = connect()
    conn.autocommit(False)
    try:
        run(conn, "SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED")
        barrier.wait()
        posted, held = run(conn, "SELECT posted_minor, held_minor FROM account_balances "
                                 "WHERE account_id = 2 FOR UPDATE")[0]
        if posted - held >= amount:
            run(conn, "UPDATE account_balances SET held_minor = held_minor + %s WHERE account_id = 2", (amount,))
            conn.commit()
            results.append("held")
        else:
            conn.rollback()
            results.append("insufficient")
    except Exception as exc:  # surfaced by the assertion below
        results.append(f"error: {exc}")
    finally:
        conn.close()


def concurrency(conn):
    for round_no in range(5):
        run(conn, "UPDATE account_balances SET held_minor = 0 WHERE account_id = 2")
        results, barrier = [], threading.Barrier(50)
        threads = [threading.Thread(target=hold_worker, args=(100, barrier, results)) for _ in range(50)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        held = run(conn, "SELECT held_minor FROM account_balances WHERE account_id = 2")[0][0]
        check(f"round {round_no + 1}: 50 parallel holds of 100 on 1000 -> exactly 10 succeed",
              results.count("held") == 10 and results.count("insufficient") == 40 and held == 1000)


def main():
    conn = connect()
    migrate(conn)
    seed(conn)
    guards(conn)
    concurrency(conn)
    print(f"\n{len(FAILURES)} failure(s)")
    sys.exit(1 if FAILURES else 0)


if __name__ == "__main__":
    main()
