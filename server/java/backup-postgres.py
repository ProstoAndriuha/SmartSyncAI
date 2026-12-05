"""Take and check a consistent daily PostgreSQL archive."""
import os
from pathlib import Path
from datetime import datetime, timezone
import subprocess
import sys
import tempfile
import time

state = Path(sys.argv[1]).resolve()
directory = state / "postgres-backups"
directory.mkdir(exist_ok=True)
database = "smartsync"
password = (state / "postgres.key").read_text().strip()
destination = directory / (datetime.now(timezone.utc).strftime("%Y-%m-%d") + ".dump")
with tempfile.TemporaryDirectory(dir=directory) as work:
    temporary = Path(work)
    secret = temporary / "pgpass"
    secret.write_text("127.0.0.1:5432:smartsync:smartsync_app:" + password + "\n")
    secret.chmod(0o600)
    dump = temporary / "database.dump"
    environment = {**os.environ, "PGPASSFILE": str(secret)}
    subprocess.run(["pg_dump", "--host=127.0.0.1", "--username=smartsync_app", "--format=custom",
                    "--no-password", "--file=" + str(dump), database], env=environment, check=True)
    subprocess.run(["pg_restore", "--list", str(dump)], check=True, stdout=subprocess.DEVNULL)
    dump.replace(destination)
for archive in directory.glob("????-??-??.dump"):
    if archive.stat().st_mtime < time.time() - 7 * 86400:
        archive.unlink()
