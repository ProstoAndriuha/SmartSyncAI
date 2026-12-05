"""Verify file delivery outside projects through the public HTTPS origin."""
from io import BytesIO
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener
from pathlib import PurePosixPath
from zipfile import ZipFile
import base64
import json
import secrets
import sys

endpoint = sys.argv[1].rstrip("/")
origin = endpoint[:-4] if endpoint.endswith("/api") else endpoint

class DeliveryRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if endpoint == origin and newurl.startswith(origin + "/smartsync/share/"):
            newurl = origin + newurl[len(origin + "/smartsync"):]
        return super().redirect_request(req, fp, code, msg, headers, newurl)

opener = build_opener(DeliveryRedirect())

def request(url, body=None, token=None, headers=None):
    headers = dict(headers or {})
    if token is not None:
        headers["Authorization"] = "Bearer " + token
    if isinstance(body, dict):
        body = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    with opener.open(Request(url, data=body, headers=headers), timeout=80) as handle:
        return handle.read(), handle.headers, handle.url

def create_user():
    return request(endpoint + "/auth/register", {
        "username": "delivery-" + secrets.token_hex(5), "password": secrets.token_urlsafe(20)
    })[0].decode()

def deliver(user, name, payload, mode):
    data, _, _ = request(endpoint + "/deliveries", payload, user, {
        "Content-Type": "application/octet-stream",
        "X-SmartSync-Name": base64.urlsafe_b64encode(name.encode()).decode(),
        "X-SmartSync-Format": mode,
    })
    return json.loads(data)

def check_denied(url, status, body=None, token=None, retry_page=False):
    try:
        request(url, body, token)
    except HTTPError as e:
        assert e.code == status, (e.code, e.read())
        if retry_page:
            assert e.headers["Content-Type"].startswith("text/html")
            assert b'<form action="/smartsync/share/"' in e.read()
    else:
        raise AssertionError("Request was unexpectedly allowed")

owner, stranger = create_user(), create_user()
data = b"\x00SmartSync delivery snapshot\xff"
sent = deliver(owner, "Résumé & <test>.bin", data, "original")
code = sent["code"]
path = origin + "/share/" + code
assert sent["name"] == "Résumé & <test>.bin" and sent["bytes"] == len(data)
landing, _, _ = request(path)
assert "Résumé &amp; &lt;test&gt;.bin" in landing.decode()
formatted = "-".join(code[i:i+4].lower() for i in range(0,16,4))
assert request(origin + "/share/?code=" + formatted)[2] == path
download, headers, _ = request(path+"/download")
assert download == data
assert headers["Content-Type"] == "application/octet-stream"
assert "filename*=UTF-8''R%C3%A9sum%C3%A9" in headers["Content-Disposition"]
check_denied(endpoint+"/deliveries/revoke", 404, {"code":code}, stranger)
request(endpoint+"/deliveries/revoke", {"code":code}, owner)
check_denied(path+"/download", 404, retry_page=True)
check_denied(origin+"/share/?code=INVALID", 404, retry_page=True)
print("PASS original file, browser link without account, short code, filename escaping, owner revocation and retry form", flush=True)

archive = BytesIO()
with ZipFile(archive, "w") as doc:
    doc.writestr("[Content_Types].xml", """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""")
    doc.writestr("_rels/.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""")
    doc.writestr("word/document.xml", """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>SmartSync standalone delivery</w:t></w:r></w:p></w:body></w:document>""")
pdf = deliver(owner, "sample.docx", archive.getvalue(), "pdf")
assert PurePosixPath(pdf["name"]).suffix == ".pdf"
pdf_payload, _, _ = request(origin + "/share/" + pdf["code"] + "/download")
assert pdf_payload.startswith(b"%PDF-") and len(pdf_payload)>1000
request(endpoint+"/deliveries/revoke", {"code":pdf["code"]}, owner)
print("PASS standalone DOCX → PDF before issuing public link", flush=True)

if "--check-cap" in sys.argv:
    active = []
    try:
        for _ in range(64):
            active.append(deliver(owner, "empty.txt", b"", "original")["code"])
        try:
            deliver(owner, "empty.txt", b"", "original")
        except HTTPError as error:
            assert error.code == 429, (error.code, error.read())
        else:
            raise AssertionError("Expected an active-link limit even for empty files")
        request(endpoint+"/deliveries/revoke", {"code":active[-1]}, owner)
        active.pop()
        active.append(deliver(owner, "empty.txt", b"", "original")["code"])
        print("PASS empty files count toward the active-link limit; revocation frees a slot", flush=True)
    finally:
        for code in active:
            request(endpoint+"/deliveries/revoke", {"code":code}, owner)
