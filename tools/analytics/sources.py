"""Public mirror lists. Only the authenticated panel may publish a revision."""
import json
import re
import sqlite3
import protection
from contextlib import closing
from html import escape
from pathlib import Path
from urllib.parse import parse_qs

LABELS = {"rutracker": "RuTracker", "rutor": "Rutor", "hdrezka": "HDRezka", "jacred": "JacRed"}
TEMPLATE = Path(__file__).with_name("sources.html").read_text(encoding="utf-8")
HOST = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}")


def normalize(key, text):
    result = []
    for line, raw in enumerate(text.splitlines(), 1):
        if not raw.strip():
            continue
        host = raw.strip().lower().removeprefix("https://").removesuffix("/")
        if len(host) > 253 or not HOST.fullmatch(host) or host.endswith((".local", ".localhost", ".internal")):
            raise ValueError(f"{LABELS[key]}, строка {line}. Укажите домен без пути, порта и параметров.")
        address = "https://" + host
        if address not in result:
            result.append(address)
    if len(result) > 32:
        raise ValueError(f"{LABELS[key]}. Оставьте не более 32 адресов.")
    return result


def read(db):
    db.execute("""CREATE TABLE IF NOT EXISTS sources (
        id INTEGER PRIMARY KEY CHECK(id=1), revision INTEGER NOT NULL, payload TEXT NOT NULL)""")
    row = db.execute("SELECT revision,payload FROM sources WHERE id=1").fetchone()
    return row or (0, json.dumps({k: [] for k in LABELS}))


def store_signed(db, revision, payload):
    signature = protection.sign_lists(revision, payload)
    db.execute("CREATE TABLE IF NOT EXISTS list_signature (id INTEGER PRIMARY KEY, revision INTEGER, signature TEXT)")
    db.execute("INSERT OR REPLACE INTO list_signature VALUES (1,?,?)", (revision, signature))


def publish(db, fields):
    lists = {k: normalize(k, fields[k]) for k in LABELS}
    payload = json.dumps(lists, separators=(",", ":"))
    db.execute("BEGIN IMMEDIATE")
    revision, _ = read(db)
    if str(revision) != fields["revision"]:
        raise ValueError("Списки уже изменены в другой вкладке. Откройте страницу заново.")
    db.execute("INSERT OR REPLACE INTO sources VALUES (1,?,?)", (revision + 1, payload))
    store_signed(db, revision + 1, payload)
    db.commit()
    return revision + 1, payload


def handle(env, respond, path, origin):
    with closing(sqlite3.connect(path)) as db:
        revision, payload = read(db)
        if env["PATH_INFO"] == "/v1/sources":
            headers = [("Content-Type", "application/json")]
            if revision:
                row = db.execute("SELECT signature FROM list_signature WHERE id=1 AND revision=?", (revision,)).fetchone()
                if not row:
                    respond("503 Service Unavailable", [])
                    return []
                headers += [("X-MovieQ-Revision", str(revision)), ("X-MovieQ-Signature", row[0])]
            else:
                headers += [("X-MovieQ-Revision", "0"), ("X-MovieQ-Signature", protection.sign_lists(0, payload))]
            respond("200 OK", headers)
            return [payload.encode()]
        status, notice = "200 OK", ""
        fields = {k: "\n".join(v) for k, v in json.loads(payload).items()}
        if env["REQUEST_METHOD"] == "POST":
            if env.get("HTTP_ORIGIN") != origin:
                respond("403 Forbidden", [])
                return []
            size = env.get("CONTENT_LENGTH") or ""
            if (env.get("CONTENT_TYPE") != "application/x-www-form-urlencoded"
                    or not size.isdigit() or not 0 < int(size) <= 65536):
                respond("400 Bad Request", [])
                return []
            try:
                form = parse_qs(env["wsgi.input"].read(int(size)).decode("ascii"),
                                strict_parsing=True, errors="strict", keep_blank_values=True, max_num_fields=5)
                if set(form) != set(LABELS) | {"revision"}:
                    raise ValueError
            except ValueError:
                respond("400 Bad Request", [])
                return []
            fields = {k: values[0] for k, values in form.items()}
            revision = fields["revision"]
            try:
                publish(db, fields)
            except ValueError as exc:
                status, notice = "400 Bad Request", f'<p role="alert">{escape(str(exc))}</p>'
            else:
                respond("303 See Other", [("Location", "/sources?saved=1")])
                return []
        elif env.get("QUERY_STRING") == "saved=1":
            notice = '<p role="status">Списки опубликованы. Приложение получит их при следующем запуске.</p>'
        blocks = "".join(
            f'<label>{label}<textarea name="{key}" rows="7" spellcheck="false" autocapitalize="off" '
            f'placeholder="https://mirror.example">{escape(fields[key])}</textarea></label>'
            for key, label in LABELS.items())
        respond(status, [("Content-Type", "text/html; charset=utf-8")])
        return [TEMPLATE.format(notice=notice, revision=escape(str(revision)), blocks=blocks).encode()]
