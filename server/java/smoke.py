"""Check SmartSync against an isolated server or with a disposable project."""
import ast
import base64
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
import hashlib
import hmac
import json
import secrets
import struct
import sys
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from zipfile import ZipFile

endpoint = sys.argv[1].rstrip("/")
suffix = secrets.token_hex(4)
check_ai = "--skip-ai" not in sys.argv
password = secrets.token_urlsafe(20)

def call(path, token=None, data=None, method=None, raw=False, as_json=False):
    headers = {"Authorization": "Bearer " + token} if token else {}
    if isinstance(data, dict):
        data = json.dumps(data).encode()
        headers["Content-Type"] = "application/json"
    if as_json:
        headers["Accept"] = "application/json"
    with urlopen(Request(endpoint+path, data=data, method=method, headers=headers), timeout=85) as response:
        answer = response.read()
    return answer if raw else json.loads(answer) if as_json else answer.decode()

def reject(status, *args, **kwargs):
    try:
        call(*args, **kwargs)
    except HTTPError as error:
        assert error.code == status, (error.code, error.read().decode())
    else:
        raise AssertionError("Expected HTTP "+str(status))

assert call("/health").strip()=="SmartSync AI"
owner_name, editor_name, viewer_name = [f"it-{role}-{suffix}" for role in ("own","edit","view")]
def register(name):
    return call("/auth/register", data={"username":name,"password":password})
owner, editor, viewer = [register(name) for name in (owner_name,editor_name,viewer_name)]
project = call("/projects/create",owner,{"name":"Integration "+suffix})
route="/p/"+project
call(route+"/invitenick",owner,{"nickname":editor_name,"role":"editor"})
assert not call("/invitations",viewer,as_json=True)
inbox=call("/invitations",editor,as_json=True)
assert len(inbox)==1 and inbox[0]["sender"]==owner_name
reject(404,route+"/manifest",editor)
reject(404,"/invitations/accept",viewer,{"id":inbox[0]["id"]})
assert call("/invitations/accept",editor,{"id":inbox[0]["id"]})==project
assert not call("/invitations",editor,as_json=True)
code=call(route+"/invite",owner,{"role":"reader"})
assert ("smartsync://invite/"+code) in call("/invite/"+code)
assert call("/projects/join",owner,{"code":code})==project
assert call("/projects/join",editor,{"code":code})==project
assert next(item for item in call("/projects",editor,as_json=True) if item["id"]==project)["role"]=="editor"
assert call("/projects/join",viewer,{"code":code})==project
reject(404,"/projects/join",viewer,{"code":code})
assert call("/projects",viewer,as_json=True)[0]["role"]=="reader"
reject(403,route+"/commit",viewer,{"revision":0,"files":{}})
print("PASS secure invite by nickname, acceptance, link page and single use, reader and project isolation", flush=True)

race_project = call("/projects/create",owner,{"name":"Invite race "+suffix})
race_code = call("/p/"+race_project+"/invite",owner,{"role":"reader"})
def try_race_invite(token):
    try:
        assert call("/projects/join",token,{"code":race_code})==race_project
        return 200
    except HTTPError as error:
        return error.code
with ThreadPoolExecutor(2) as concurrent:
    assert sorted(concurrent.map(try_race_invite,[editor,viewer]))==[200,404]
print("PASS concurrent redemption assigns the invitation once", flush=True)

secret=call("/auth/totp/start",editor,{})
step=int(time.time())//30
digest=hmac.new(base64.b32decode(secret),struct.pack(">Q",step),hashlib.sha1).digest()
code=f"{(struct.unpack_from('>I',digest,digest[-1]&15)[0]&0x7fffffff)%1_000_000:06d}"
recovery=call("/auth/totp/confirm",editor,{"code":code}).splitlines()
assert len(recovery)==8
reject(428,"/auth/login",data={"username":editor_name,"password":password})
extra=call("/auth/login",data={"username":editor_name,"password":password,"otp":code})
reject(401,"/auth/login",data={"username":editor_name,"password":password,"otp":code})
recovered=call("/auth/login",data={"username":editor_name,"password":password,"otp":recovery[0]})
reject(401,"/auth/login",data={"username":editor_name,"password":password,"otp":recovery[0]})
call("/auth/totp/disable",recovered,{"code":recovery[1]})
assert call("/auth/totp",extra)=="off"
print("PASS Argon2id sign-in and TOTP setup, replay protection, recovery, disabling", flush=True)

def upload(token, value):
    data=value if isinstance(value,bytes) else value.encode()
    digest=hashlib.sha256(data).hexdigest()
    call(route+"/blob/"+digest,token,data,method="PUT")
    return digest

base=upload(owner,'def config():\n    return {"retries": 2, "timeout": 3}\n')
head=int(call(route+"/commit",owner,{"revision":0,"files":{"config.py":base}}))
call(route+"/lock",owner,{"path":"config.py"})
local=upload(editor,'def config():\n    return {"retries": 4, "timeout": 3}\n')
reject(423,route+"/commit",editor,{"revision":head,"files":{"config.py":local}})
reject(423,route+"/unlock",editor,{"path":"config.py"})
assert call(route+"/locks",editor,as_json=True)[0]["owner"]==owner_name
call(route+"/unlock",owner,{"path":"config.py"})
remote=upload(owner,'def config():\n    return {"retries": 2, "timeout": 8}\n')
head=int(call(route+"/commit",owner,{"revision":head,"files":{"config.py":remote}}))
if check_ai:
    result=call(route+"/merge",editor,{"path":"config.py","base":base,"local":local,"remote":remote})
    assert result.startswith("merged\n"), result
    assert ast.literal_eval(ast.parse(result.split("\n",1)[1]).body[0].body[0].value)=={"retries":4,"timeout":8}
    print("PASS real same-line AI merge", flush=True)
print("PASS lock ownership and publication after unlocking", flush=True)

archive=BytesIO()
with ZipFile(archive,"w") as doc:
    doc.writestr("[Content_Types].xml", '''<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels"
 ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Override PartName="/word/document.xml"
 ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>''')
    doc.writestr("_rels/.rels", '''<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1"
 Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>''')
    doc.writestr("word/document.xml", '''<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Orion launch port is 7193.</w:t></w:r></w:p></w:body></w:document>''')
content=archive.getvalue()
sha=upload(owner,content)
head=int(call(route+"/commit",owner,{"revision":head,"files":{"orion.docx":sha}}))
pdf=call(route+"/pdf",viewer,{"path":"orion.docx"},raw=True)
assert pdf.startswith(b"%PDF-") and len(pdf)>1000
assert call(route+"/blob/"+sha,viewer,raw=True)==content
required={"lock","unlock","publish","pdf"}
if check_ai:
    query=call(route+"/ask",viewer,{"question":"What is the Orion launch port?"},as_json=True)
    assert "7193" in query["text"] and "orion.docx" in query["sources"], query
    required.add("assistant")
    print("PASS pgvector retrieval and grounded AI answer", flush=True)
audit=call(route+"/audit",owner,as_json=True)
assert required <= {e["kind"] for e in audit}
assert sorted(e["user"] for e in audit if e["kind"]=="joined")==sorted([editor_name,viewer_name])
print("PASS DOCX→PDF through LibreOffice, original retained and audit", flush=True)
