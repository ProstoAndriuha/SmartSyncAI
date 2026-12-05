"""Check collaboration permissions and AI decisions with disposable accounts."""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import secrets
import sys
from urllib.error import HTTPError
from urllib.request import Request, urlopen


endpoint = sys.argv[1].rstrip("/")
suffix = secrets.token_hex(5)
password = secrets.token_urlsafe(18)


def call(path, token=None, value=None, *, method=None, accept_json=False, protocol=None, expected=200):
    headers = {"Authorization": "Bearer " + token} if token else {}
    if protocol is not None:
        headers["X-SmartSync-Protocol"] = protocol
    if isinstance(value, dict):
        headers["Content-Type"] = "application/json"
        value = json.dumps(value).encode()
    if accept_json:
        headers["Accept"] = "application/json"
    try:
        with urlopen(Request(endpoint + path, data=value, headers=headers, method=method), timeout=45) as result:
            status, body = result.status, result.read()
    except HTTPError as error:
        status, body = error.code, error.read()
    assert status == expected, (path, status, expected, body.decode(errors="replace"))
    return json.loads(body) if accept_json and status == 200 else body.decode()


def account(role):
    name = "collab-" + role + "-" + suffix
    return name, call("/auth/register", value={"username": name, "password": password})


def sign_in(name):
    return call("/auth/login", value={"username": name, "password": password})


owner_name, owner = account("owner")
admin_name, admin = account("admin")
local_name, local = account("local")
remote_name, remote = account("remote")
other_name, other = account("editor")
reader_name, reader = account("reader")
local_second = sign_in(local_name)
other_second = sign_in(other_name)
project = call("/projects/create", owner, {"name": "Collaboration QA " + suffix})
route = "/p/" + project


def member(token, name, role, expected=200):
    return call(route + "/member", token, {"user": name, "role": role}, expected=expected)


def join(token, role):
    code = call(route + "/invite", owner, {"role": role})
    assert call("/projects/join", token, {"code": code}) == project


def members(token):
    return {person["user"]: person["role"] for person in call(route + "/members", token, accept_json=True)}


def upload(token, values):
    body = json.dumps(values, separators=(",", ":")).encode()
    digest = hashlib.sha256(body).hexdigest()
    call(route + "/blob/" + digest, token, body, method="PUT")
    return digest


def commit(token, revision, files, expected=200, editing=False):
    result = call(route + "/commit", token, {"revision": revision, "files": files, "editing": editing}, expected=expected)
    return int(result) if expected == 200 else result


def head(token=owner):
    return call(route + "/manifest", token, accept_json=True)


def conflict(path, editing=False):
    base = upload(owner, {"alpha": 1, "beta": 1})
    revision = commit(owner, head()["revision"], {path: base})
    remote_blob = upload(remote, {"alpha": 1, "beta": 2})
    commit(remote, revision, {path: remote_blob}, editing=editing)
    local_blob = upload(local, {"alpha": 2, "beta": 1})
    return {"path": path, "base": base, "local": local_blob, "remote": remote_blob}


def propose(token, versions, expected=200):
    return call(route + "/propose", token, versions, accept_json=expected == 200, expected=expected)


def decision(token, proposal, accept, expected=200):
    result = call(route + "/decide", token, {"id": proposal["id"], "accept": accept}, expected=expected)
    return int(result) if expected == 200 else result


def proposal_as(token, proposal):
    return next(row for row in call(route + "/proposals", token, accept_json=True) if row["id"] == proposal["id"])


try:
    for token in (admin, local, remote, other):
        join(token, "editor")
    join(reader, "reader")
    member(owner, admin_name, "admin")
    assert members(owner)[admin_name] == "admin"
    assert call("/projects", admin).split("\t")[-1] == "editor"
    assert call("/projects", admin, protocol="2").split("\t")[-1] == "admin"
    call(route + "/status", reader, {"version": "2.0.0", "platform": "Android", "state": "ready"})
    reader_member = next(row for row in call(route + "/members", owner, accept_json=True) if row["user"] == reader_name)
    assert reader_member["platform"] == "Android" and reader_member["version"] == "2.0.0"
    member(other, reader_name, "editor", expected=403)
    member(admin, reader_name, "admin", expected=403)
    member(admin, admin_name, "remove", expected=403)
    member(owner, owner_name, "remove", expected=409)
    call(route + "/invite", other, {"role": "reader"}, expected=403)
    assert call(route + "/invite", admin, {"role": "reader"})
    no_write = upload(owner, {"test": 1})
    commit(reader, 0, {"denied.json": no_write}, expected=403)
    print("PASS member list, roles, admin invitations, and reader/editor/owner protections", flush=True)

    inputs = conflict("approved.json")
    wrong_base = upload(local, {"elsewhere": "not part of this file"})
    propose(local, {**inputs, "base": wrong_base}, expected=400)
    with ThreadPoolExecutor(2) as pool:
        proposals = list(pool.map(lambda token: propose(token, inputs), [local, local_second]))
    proposal = proposals[0]
    assert proposal["id"] == proposals[1]["id"]
    assert proposal["localAuthor"] == local_name and proposal["remoteAuthor"] == remote_name
    assert proposal["status"] == "pending"
    assert json.loads(proposal["content"]) == {"alpha": 2, "beta": 2}
    for token in (local, local_second, remote, admin, owner):
        assert proposal_as(token, proposal)["canDecide"]
    for token in (other, reader):
        assert not proposal_as(token, proposal)["canDecide"]
        decision(token, proposal, True, expected=403)
        decision(token, proposal, False, expected=403)
    revision = decision(remote, proposal, True)
    assert head()["revision"] == revision and head()["files"]["approved.json"] == proposal["result"]
    assert decision(local_second, proposal, True) == revision
    assert propose(local_second, inputs)["status"] == "applied"
    decision(remote, proposal, False, expected=409)
    print("PASS two sessions share authorship, only authors/managers can decide, approval is idempotent", flush=True)

    rejected = propose(local, conflict("rejected.json"))
    before_reject = head()["revision"]
    assert decision(admin, rejected, False) == before_reject
    later = commit(owner, before_reject, {"unrelated.json": no_write})
    assert later != before_reject
    assert decision(admin, rejected, False) == before_reject
    decision(local, rejected, True, expected=409)
    assert proposal_as(local, rejected)["status"] == "rejected"

    stale_inputs = conflict("stale.json")
    stale = propose(local, stale_inputs)
    latest = upload(remote, {"alpha": 1, "beta": 3})
    commit(remote, head()["revision"], {"stale.json": latest})
    observed = proposal_as(owner, stale)
    assert observed["status"] == "stale" and not observed["canDecide"]
    assert propose(local_second, stale_inputs)["id"] == stale["id"]
    propose(local, {**stale_inputs, "local": no_write}, expected=409)
    decision(admin, stale, True, expected=409)
    assert head()["files"]["stale.json"] == latest

    managed = propose(local, conflict("admin-approved.json", editing=True))
    assert any(row["path"] == managed["path"] and row["kind"] == "autosave"
               for row in call(route + "/locks", owner, accept_json=True))
    assert decision(admin, managed, True) == head()["revision"]
    assert proposal_as(owner, managed)["status"] == "applied"
    assert not any(row["path"] == managed["path"] for row in call(route + "/locks", owner, accept_json=True))

    reserved = propose(local, conflict("reserved.json"))
    call(route + "/lock", remote, {"path": reserved["path"]})
    decision(admin, reserved, True, expected=423)
    call(route + "/unlock", remote, {"path": reserved["path"]})
    call(route + "/edit", remote, {"path": reserved["path"], "sha": reserved["remote"]})
    decision(admin, reserved, True, expected=423)
    call(route + "/finish", remote, {"path": reserved["path"]})
    assert decision(admin, reserved, True) == head()["revision"]
    print("PASS stable rejection, stale data is not overwritten, and admin approval works", flush=True)

    owned = propose(local, conflict("downgraded.json"))
    lock_revision = head()["files"]["downgraded.json"]
    call(route + "/edit", local, {"path": "downgraded.json", "sha": lock_revision})
    member(admin, local_name, "reader")
    assert not any(row["owner"] == local_name for row in call(route + "/locks", owner, accept_json=True))
    decision(local_second, owned, True, expected=403)
    propose(local, inputs, expected=403)
    member(admin, local_name, "editor")
    assert proposal_as(local_second, owned)["canDecide"]
    assert decision(local_second, owned, True) == head()["revision"]
    member(admin, other_name, "remove")
    for token in (other, other_second):
        assert call("/projects", token, accept_json=True) == []
        for action in ("/manifest", "/members", "/proposals"):
            call(route + action, token, expected=404)
        decision(token, managed, True, expected=404)
    call("/auth/logout", local_second, {})
    call(route + "/members", local_second, expected=401)
    assert members(local)[local_name] == "editor"
    print("PASS both sessions respect downgrades and removals, logout preserves the other session", flush=True)
finally:
    call(route + "/delete", owner, {})
