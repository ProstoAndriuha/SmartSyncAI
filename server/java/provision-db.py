"""Provision isolated SmartSync databases on the existing PostgreSQL instance."""
from pathlib import Path
import os
import secrets
import subprocess
import sys

state = Path(sys.argv[1]).resolve()
owner = "smartsync_app"
target = sys.argv[2]
if target not in ("smartsync", "smartsync_stage"):
    raise SystemExit("Unknown SmartSync database")

def sql(database, statement):
    return subprocess.run(["runuser", "-u", "postgres", "--", "psql", "-X", "-Atq", "-v", "ON_ERROR_STOP=1", "-d", database],
                          input=statement, text=True, check=True, capture_output=True).stdout.strip()

def save(name, value):
    file = state / name
    if not file.exists():
        fd = os.open(file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o640)
        with os.fdopen(fd, "wb") as stream:
            stream.write(value)
        subprocess.run(["chown", "root:smartsync", str(file)], check=True)
    return file

password = save("postgres.key", (secrets.token_urlsafe(40) + "\n").encode()).read_text().strip()
if not all(char.isalnum() or char in "_-" for char in password):
    raise SystemExit("Invalid database password format")
save("otp.key", secrets.token_bytes(32))
if not sql("postgres", f"SELECT 1 FROM pg_roles WHERE rolname='{owner}';"):
    sql("postgres", f"CREATE ROLE {owner} LOGIN PASSWORD '{password}';")
if not sql("postgres", f"SELECT 1 FROM pg_database WHERE datname='{target}';"):
    sql("postgres", f"CREATE DATABASE {target} OWNER {owner};")
sql(target, f"CREATE EXTENSION IF NOT EXISTS vector; GRANT USAGE,CREATE ON SCHEMA public TO {owner};")
print("Database ready:", target)
