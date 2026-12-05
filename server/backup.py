"""Create and verify a consistent SQLite backup while SmartSync is online."""
from contextlib import closing
from datetime import datetime, timedelta, timezone
from pathlib import Path
import sqlite3
import sys

source = Path(sys.argv[1]).resolve()
destination = source.parent / "backups"
destination.mkdir(exist_ok=True)
now = datetime.now(timezone.utc)
snapshot = destination / (now.strftime("%Y-%m-%d") + ".sqlite")
pending = snapshot.with_suffix(".pending")
try:
    with closing(sqlite3.connect(source.as_uri() + "?mode=ro", uri=True)) as live, closing(sqlite3.connect(pending)) as backup:
        live.backup(backup)
        backup.execute("PRAGMA journal_mode=DELETE").fetchone()
        if backup.execute("PRAGMA quick_check").fetchone() != ("ok",):
            raise RuntimeError("SQLite backup failed its integrity check")
    pending.replace(snapshot)
finally:
    pending.unlink(missing_ok=True)

cutoff = (now - timedelta(days=7)).timestamp()
for path in destination.glob("????-??-??.sqlite"):
    if path.stat().st_mtime < cutoff:
        path.unlink()
