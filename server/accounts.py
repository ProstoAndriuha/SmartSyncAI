"""Passwords, sessions and project membership for SmartSync."""
import ctypes as c
import hashlib
import re
import secrets
from threading import BoundedSemaphore
import time

NAME = re.compile(r"[a-z0-9][a-z0-9_-]{2,47}")
TOKEN = re.compile(r"[A-Za-z0-9_-]{32,128}")
SESSION_LIFETIME = 60 * 86400
AUTH_WORK = BoundedSemaphore(2)


class Problem(Exception):
    def __init__(self, status, message):
        self.status = status
        super().__init__(message)


argon = c.CDLL("libargon2.so.1")
argon.argon2id_hash_encoded.argtypes = (
    c.c_uint32, c.c_uint32, c.c_uint32, c.c_char_p, c.c_size_t,
    c.c_char_p, c.c_size_t, c.c_size_t, c.c_char_p, c.c_size_t,
)
argon.argon2id_hash_encoded.restype = c.c_int
argon.argon2id_verify.argtypes = (c.c_char_p, c.c_char_p, c.c_size_t)
argon.argon2id_verify.restype = c.c_int


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def password_hash(password):
    salt = secrets.token_bytes(16)
    encoded = c.create_string_buffer(256)
    status = argon.argon2id_hash_encoded(3, 65536, 1, password, len(password), salt, len(salt), 32, encoded, len(encoded))
    if status != 0:
        raise RuntimeError("Argon2id failed")
    return encoded.value.decode()


SCHEMA = """
    CREATE TABLE IF NOT EXISTS account(name TEXT PRIMARY KEY, password TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS session(
        token TEXT PRIMARY KEY, account TEXT NOT NULL, expires INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS team_project(project TEXT PRIMARY KEY, name TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS team_member(
        project TEXT, account TEXT, role TEXT NOT NULL, PRIMARY KEY(project, account)
    );
    CREATE TABLE IF NOT EXISTS invitation(
        token TEXT PRIMARY KEY, project TEXT NOT NULL, expires INTEGER NOT NULL
    );
"""


def authenticate(database, name, password, register, reserved):
    name = name.strip().lower()
    encoded = password.encode()
    if not NAME.fullmatch(name) or not 8 <= len(encoded) <= 256:
        raise Problem(400, "Alege un utilizator de cel puțin 3 caractere și o parolă de cel puțin 8 caractere.")
    if not AUTH_WORK.acquire(blocking=False):
        raise Problem(429, "Prea multe încercări. Încearcă peste câteva secunde.")
    try:
        with database() as db:
            account = db.execute("SELECT password FROM account WHERE name=?", (name,)).fetchone()
        if register and (account or name in reserved):
            raise Problem(409, "Acest nume de utilizator este deja folosit.")
        if register:
            hashed = password_hash(encoded)
        elif account is None:
            password_hash(encoded)
            raise Problem(401, "Utilizator sau parolă incorectă.")
        elif argon.argon2id_verify(account[0].encode(), encoded, len(encoded)) != 0:
            raise Problem(401, "Utilizator sau parolă incorectă.")
        secret = secrets.token_urlsafe(32)
        now = int(time.time())
        with database(write=True) as db:
            if register:
                created = db.execute("INSERT OR IGNORE INTO account VALUES (?,?)", (name, hashed))
                if not created.rowcount:
                    raise Problem(409, "Acest nume de utilizator este deja folosit.")
            db.execute("DELETE FROM session WHERE expires<=?", (now,))
            db.execute("INSERT INTO session VALUES (?,?,?)", (digest(secret), name, now + SESSION_LIFETIME))
        return name + ":" + secret
    finally:
        AUTH_WORK.release()


def session_projects(database, name, secret):
    with database() as db:
        session = db.execute("SELECT 1 FROM session WHERE token=? AND account=? AND expires>?",
                             (digest(secret), name, int(time.time()))).fetchone()
        if not session:
            return None
        return dict(db.execute("SELECT project,role FROM team_member WHERE account=?", (name,)))


def new_project(database, owner, name):
    name = name.strip()
    if not name or len(name) > 80 or any(ord(char) < 32 or ord(char) == 127 for char in name):
        raise Problem(400, "Introdu un nume de proiect de cel mult 80 de caractere.")
    project = "p-" + secrets.token_hex(12)
    with database(write=True) as db:
        db.execute("INSERT INTO team_project VALUES (?,?)", (project, name))
        db.execute("INSERT INTO team_member VALUES (?,?,?)", (project, owner, "owner"))
    return project


def new_invitation(database, project):
    token = secrets.token_urlsafe(24)
    now = int(time.time())
    with database(write=True) as db:
        db.execute("DELETE FROM invitation WHERE expires<=?", (now,))
        db.execute("INSERT INTO invitation VALUES (?,?,?)", (digest(token), project, now + 7 * 86400))
    return token


def join(database, member, token):
    if not TOKEN.fullmatch(token):
        raise Problem(404, "Invitația este invalidă sau a expirat.")
    fingerprint = digest(token)
    with database(write=True) as db:
        invitation = db.execute("SELECT project FROM invitation WHERE token=? AND expires>?",
                                (fingerprint, int(time.time()))).fetchone()
        if not invitation:
            raise Problem(404, "Invitația este invalidă sau a expirat.")
        project = invitation[0]
        db.execute("INSERT OR IGNORE INTO team_member VALUES (?,?,?)", (project, member, "editor"))
        db.execute("DELETE FROM invitation WHERE token=?", (fingerprint,))
    return project
