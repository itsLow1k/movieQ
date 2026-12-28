"""Separate signing domains for public lists and untrusted app counters."""
import base64
import hashlib
import hmac
import re
import time
from pathlib import Path
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

KEYS = Path("/etc/movieq")
WINDOW = 5


def sign_lists(revision, payload):
    private = serialization.load_pem_private_key((KEYS / "sources.pem").read_bytes(), password=None)
    message = f"movieQ-sources-v1\n{revision}\n{payload}".encode()
    return base64.b64encode(private.sign(message, ec.ECDSA(hashes.SHA256()))).decode()


def verify_report(body, header):
    match = re.fullmatch(r"v1\.([0-9]{7,10})\.([0-9a-f]{32})\.([0-9a-f]{64})", header)
    if not match:
        return None
    minute, nonce, signature = match.groups()
    if abs(int(time.time() // 60) - int(minute)) > WINDOW:
        return None
    key = bytes.fromhex((KEYS / "reports.key").read_text().strip())
    if len(key) != 32:
        return None
    message = f"POST\n/v1/count\n{minute}\n{nonce}\n".encode() + body
    if not hmac.compare_digest(signature, hmac.digest(key, message, hashlib.sha256).hex()):
        return None
    return nonce, int(minute) + WINDOW


def reserve(db, ticket):
    # Same SQLite transaction as the aggregate. A retry cannot increment it twice.
    db.execute("CREATE TABLE IF NOT EXISTS recent (nonce TEXT PRIMARY KEY, expires INTEGER NOT NULL) WITHOUT ROWID")
    db.execute("CREATE INDEX IF NOT EXISTS expiry ON recent(expires)")
    now = int(time.time() // 60)
    db.execute("DELETE FROM recent WHERE expires < ?", (now,))
    return ticket[1] >= now and db.execute(
        "INSERT OR IGNORE INTO recent VALUES (?,?)", ticket).rowcount == 1
