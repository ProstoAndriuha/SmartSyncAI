"""End-to-end verification for edit reservations and unapplied AI proposals."""
import hashlib
import json
import secrets
import sys
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

endpoint = sys.argv[1].rstrip("/")
prefix = secrets.token_hex(4)
password = secrets.token_urlsafe(20)

def call(route, token=None, data=None, method=None):
    headers = {"Authorization": "Bearer " + token} if token else {}
    if isinstance(data, dict):
        data = json.dumps(data).encode()
        headers["Content-Type"] = "application/json"
    with urlopen(Request(endpoint+route, headers=headers, data=data, method=method), timeout=75) as response:
        return response.read()

def reject(status, *args, **kwargs):
    try:
        call(*args, **kwargs)
    except HTTPError as error:
        assert error.code == status, (error.code, error.read().decode())
    else:
        raise AssertionError("Expected HTTP "+str(status))

alice, bob = ["qa-edit-"+role+"-"+prefix for role in ("a","b")]
a,b = [call("/auth/register", data={"username":name,"password":password}).decode() for name in (alice,bob)]
project=call("/projects/create",a,{"name":"Edit lease QA "+prefix}).decode()
route="/p/"+project
invite=call(route+"/invite",a,{}).decode()
assert call("/projects/join",b,{"code":invite}).decode()==project

def upload(token,data):
    digest=hashlib.sha256(data).hexdigest()
    call(route+"/blob/"+digest,token,data,"PUT")
    return digest

def manifest(token):
    body=call(route+"/manifest",token).decode().splitlines()
    return int(body[0]), body[1:]

base=upload(a,b'{"retries":3}\n')
revision=int(call(route+"/commit",a,{"revision":0,"files":{"config.json":base}}))
reject(409,route+"/edit",b,{"path":"config.json","sha":"f"*64})
lease=json.loads(call(route+"/edit",a,{"path":"config.json","sha":base}))
assert lease["kind"]=="edit" and lease["owner"]==alice and lease["expires"]>=int(time.time())+590
reject(423,route+"/edit",b,{"path":"config.json","sha":base})
changed=upload(b,b'{"retries":4}\n')
reject(423,route+"/commit",b,{"revision":revision,"files":{"config.json":changed}})
reject(423,route+"/repair",b,{"path":"config.json","sha":base,"content":'{"retries":3}\n'})
call(route+"/unlock",a,{"path":"config.json"})
revision=int(call(route+"/commit",b,{"revision":revision,"files":{"config.json":changed},"editing":True}))
hold=call(route+"/locks",a).decode().split("\t")
assert hold[1]==bob and hold[3]=="autosave" and 0 < int(hold[2])-int(time.time()) <= 60
reject(423,route+"/edit",a,{"path":"config.json","sha":changed})
reject(423,route+"/finish",a,{"path":"config.json"})
independent=upload(a,b"Independent writes are allowed.\n")
revision=int(call(route+"/commit",a,{"revision":revision,"files":{"notes.txt":independent},"editing":True}))
call(route+"/finish",b,{"path":"config.json"})
manual=json.loads(call(route+"/edit",a,{"path":"config.json","sha":changed}))
assert manual["owner"]==alice and manual["kind"]=="edit"
print("PASS edit reservation, stale precondition, competing user denied, autosave lease, unrelated path continues",flush=True)

original='{"retries": 4,}\n'
before_hash=hashlib.sha256(original.encode()).hexdigest()
reject(400,route+"/repair",a,{"path":"config.json","sha":"0"*64,"content":original})
reject(400,route+"/repair",a,{"path":"secret-config.json","sha":before_hash,"content":original})
before=manifest(a)
suggestion=json.loads(call(route+"/repair",a,{"path":"config.json","sha":before_hash,
    "content":original,"instruction":"Remove the trailing comma and preserve the retries value."}))
assert suggestion["status"]=="fixed", suggestion
assert json.loads(suggestion["content"])=={"retries":4}
assert manifest(a)==before
assert call(route+"/blob/"+changed,a)==b'{"retries":4}\n'
call(route+"/unlock",a,{"path":"config.json"})
print("PASS real AI correction of invalid JSON, project history and original unchanged until Apply",flush=True)
