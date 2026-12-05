"""Import a read-consistent snapshot of the old SQLite database into an empty PostgreSQL schema."""
from pathlib import Path
from contextlib import closing
import sqlite3
import subprocess
import sys

source = Path(sys.argv[1]).resolve()
target = sys.argv[2]
if target not in ("smartsync", "smartsync_stage"):
    raise SystemExit("Unknown SmartSync database")
tables = {
    "object": "project,sha,data",
    "file": "project,path,sha",
    "revision": "id,project,author,date,changes",
    "revision_file": "revision,path,before,after",
    "ai_merge": "project,path,base,local,remote,result",
    "account": "name,password",
    "session": "token,account,expires",
    "team_project": "project,name",
    "team_member": "project,account,role",
    "invitation": "token,project,expires",
}

def field(value):
    if value is None:
        return ""
    if isinstance(value, bytes):
        value = "\\x" + value.hex()
    return '"' + str(value).replace('"', '""') + '"'

with closing(sqlite3.connect(source.as_uri()+"?mode=ro", uri=True)) as db:
    db.execute("BEGIN")
    command = ["runuser", "-u", "postgres", "--", "psql", "-X", "-v", "ON_ERROR_STOP=1", "-q", "-d", target]
    with subprocess.Popen(command, stdin=subprocess.PIPE, text=True) as pg:
        with pg.stdin as out:
            out.write("BEGIN;\n")
            for name, columns in tables.items():
                out.write(f"DO $$ BEGIN IF EXISTS (SELECT 1 FROM {name}) THEN RAISE EXCEPTION 'Target table {name} is not empty'; END IF; END $$;\n")
                out.write(f"COPY {name} ({columns}) FROM STDIN WITH (FORMAT CSV);\n")
                count = 0
                for row in db.execute(f"SELECT {columns} FROM {name}"):
                    out.write(",".join(field(value) for value in row)+"\n")
                    count += 1
                out.write("\\.\n")
                out.write(f"DO $$ BEGIN IF (SELECT count(*) FROM {name})<>{count} THEN RAISE EXCEPTION 'Count mismatch {name}'; END IF; END $$;\n")
                print(name, count, flush=True)
            out.write("SELECT setval(pg_get_serial_sequence('revision','id'), COALESCE(MAX(id),1), COUNT(*)>0) FROM revision;\nCOMMIT;\n")
        if pg.wait():
            raise SystemExit("Migration rolled back")
