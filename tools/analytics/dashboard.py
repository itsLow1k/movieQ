"""Aggregate counters with short-lived replay protection."""
import fcntl
import json
import os
import tempfile
import bcrypt
import protection
import second_factor
import sources
import diagnostics
from urllib.parse import parse_qs
import re
import sqlite3
from base64 import b64encode
from zipfile import ZipFile
from contextlib import closing
from datetime import date, datetime, timedelta, timezone
from html import escape
from pathlib import Path

DB = "/var/lib/movieq/metrics.db"
AUTH = Path("/var/lib/movieq-auth/htpasswd")
ORIGIN = "https://201.58.134.83:8443"
PASSWORD_PAGE = Path(__file__).with_name("password.html").read_text(encoding="utf-8")
TEMPLATE = Path(__file__).with_name("dashboard.html").read_text(encoding="utf-8")
REGIONS = {r["alpha_2"] for r in json.loads(
    Path("/usr/share/iso-codes/json/iso_3166-1.json").read_text())["3166-1"]}
REGION_NAMES = json.loads(Path(__file__).with_name("regions.ru.json").read_text(encoding="utf-8"))


with ZipFile(Path(__file__).with_name("flags.zip")) as archive:
    FLAGS = {name[:-4]: b64encode(archive.read(name)).decode("ascii")
             for name in archive.namelist() if name.endswith(".svg")}


BANDS = {"fast": "До 1 с", "medium": "1–3 с", "slow": "3–10 с", "long": "От 10 с"}
GROUPS = {
    "actions": ("Действия", {"launch": "Запуск", "library": "Библиотека", "settings": "Настройки",
                            "voice": "Голосовой поиск", "search": "Поиск", "torrent": "Выбор раздачи",
                            "play": "Запуск плеера HDRezka", "favorite": "Изменение избранного"}),
    "source": ("Поисковые запросы", {"HTML": "RuTracker", "RUTOR": "Rutor", "JACRED": "JacRed", "HD_REZKA": "HDRezka"}),
    "update": ("Обновления", {"offer": "Предложено", "start": "Начата загрузка", "done": "APK скачан",
                              "upgraded": "Запуск после обновления", "failed": "Сбой загрузки"}),
    "errors": ("Ошибки", {"search": "Поиск", "player": "Плеер HDRezka", "crash": "Необработанное исключение", "torrent": "TorrServe недоступен"}),
    "device": ("Установки по типу устройства", {
        "phone": "Смартфоны", "tablet": "Планшеты", "tv": "Телевизоры",
        "box": "ТВ-боксы и стики", "tvunknown": "ТВ или приставка", "other": "Прочие устройства"}),
    "version": ("Версии movieQ", {}), "android": ("Версии Android", {}),
    "region": ("Регион системы", REGION_NAMES),
    "search_time": ("Время поиска", BANDS),
    "load_time": ("Подготовка видео HDRezka", BANDS),
}


def valid(key, bucket, count):
    limit = 100 if key in ("diag", "update") else 1000
    if (key, bucket) == ("update", "upgraded"):
        limit = 1
    if not 1 <= count <= limit:
        return False
    if key == "diag":
        return diagnostics.valid(bucket)
    if key == "device":
        return count == 1 and bucket in GROUPS[key][1]
    if key == "region":
        return count == 1 and bucket in REGIONS
    if key == "android":
        return count == 1 and bucket in {str(n) for n in range(6, 21)}
    if key == "version":
        return count == 1 and bool(re.fullmatch(r"[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?", bucket))
    return key in GROUPS and bucket in GROUPS[key][1]


def connect():
    db = sqlite3.connect(DB)
    db.execute("""CREATE TABLE IF NOT EXISTS totals (
        day TEXT, metric TEXT, bucket TEXT, n INTEGER,
        PRIMARY KEY(day,metric,bucket)) WITHOUT ROWID""")
    return db


def ingest(body, today, ticket=None):
    match = re.fullmatch(rb"([a-z_]+):([a-zA-Z0-9.]+):([1-9][0-9]{0,4})", body)
    if not match:
        return False
    key, bucket, count = [s.decode("ascii") for s in match.groups()]
    if not valid(key, bucket, int(count)):
        return False
    with closing(connect()) as db, db:
        db.execute("BEGIN IMMEDIATE")
        if ticket is not None and not protection.reserve(db, ticket):
            return False
        if key == "diag":
            if not db.execute("SELECT 1 FROM totals WHERE day=? AND metric='diag' AND bucket=?",
                              (today.isoformat(), bucket)).fetchone():
                if db.execute("SELECT count(*) FROM totals WHERE day=? AND metric='diag'",
                              (today.isoformat(),)).fetchone()[0] >= 1000:
                    return False
        db.execute("""INSERT INTO totals VALUES (?,?,?,?)
            ON CONFLICT(day,metric,bucket) DO UPDATE SET n=n+excluded.n""",
                   (today.isoformat(), key, bucket, int(count)))
        db.execute("DELETE FROM totals WHERE day < ?", ((today - timedelta(days=364)).isoformat(),))
    return True


def dashboard(today, days):
    start = today - timedelta(days=days - 1)
    groups = {key: {} for key in GROUPS}
    with closing(connect()) as db:
        for key, bucket, n in db.execute(
                "SELECT metric,bucket,sum(n) FROM totals WHERE day>=? AND metric!='diag' GROUP BY metric,bucket ORDER BY 3 DESC",
                (start.isoformat(),)):
            groups[key][bucket] = n
        failures = diagnostics.render(db.execute(
            "SELECT bucket,sum(n),min(day),max(day) FROM totals WHERE day>=? AND metric='diag' "
            "GROUP BY bucket ORDER BY 2 DESC,4 DESC LIMIT 100", (start.isoformat(),)))
        launches = dict(db.execute("SELECT day,n FROM totals WHERE metric='actions' AND bucket='launch' AND day>=?",
                                   (start.isoformat(),)))
    cards = []
    for key, data in groups.items():
        name, labels = GROUPS[key]
        rows = ""
        total = sum(data.values())
        maximum = total if key == "device" else max(data.values(), default=1)
        for bucket, n in data.items():
            label = escape(labels.get(bucket, bucket))
            if key == "region" and bucket in FLAGS:
                label = f'<img class="flag" alt="" width="24" height="18" src="data:image/svg+xml;base64,{FLAGS[bucket]}">{label}'
            value = f"{n:,}"
            if key == "device":
                share = f"{100 * n / total:.1f}".replace(".", ",")
                value += f" · {share} %"
            rows += f'<div class="row"><span>{label}</span><b>{value}</b></div><meter value="{n}" max="{maximum}"></meter>'
        if key == "device" and total:
            rows += f"<small>Всего за период — {total:,}. Тип определён приблизительно. Один отчёт на установку, включая ранее установленные копии после обновления.</small>"
        cards.append(f'<section><h2>{name}</h2>{rows or "<small>Нет отчётов</small>"}</section>')
    bars = ""
    peak = max(launches.values(), default=1)
    for offset in range(days):
        day = start + timedelta(days=offset)
        n = launches.get(day.isoformat(), 0)
        bars += f'<div title="{day} · {n}" style="height:{max(2, n*100/peak)}%"></div>'
    summary = [("Запуски", sum(launches.values())), ("Поиски", sum(groups["source"].values())),
               ("Обновились¹", groups["update"].get("upgraded", 0)), ("Сбои²", sum(groups["errors"].values()))]
    return TEMPLATE.format(cards="".join(cards), bars=bars, start=start, end=today, failures=failures,
        summary="".join(f"<article>{label}<strong>{n:,}</strong></article>" for label, n in summary),
        filters="".join(f'<a aria-current="{str(days == period).lower()}" href="/?days={period}">{period} дн.</a>'
                        for period in (1, 7, 30, 90))).encode()


def change_password(body):
    try:
        fields = parse_qs(body.decode("ascii"), strict_parsing=True, errors="strict", max_num_fields=4)
        if any(len(values) != 1 for values in fields.values()):
            raise ValueError
        current, new, confirm = (fields[k][0] for k in ("current", "new", "confirm"))
    except (ValueError, KeyError):
        return "Заполните все три поля."
    if new != confirm:
        return "Новые пароли не совпадают."
    if len(new) < 12 or len(new.encode()) > 72 or not new.isprintable() or not new.strip():
        return "Используйте от 12 печатных символов и не более 72 байт."
    if len(current.encode()) > 72 or not current.isprintable():
        return "Неверный текущий пароль."
    with AUTH.with_suffix(".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        user, hashed = AUTH.read_bytes().strip().split(b":", 1)
        if user != b"movieq" or not bcrypt.checkpw(current.encode(), hashed):
            return "Неверный текущий пароль."
        if current == new:
            return "Новый пароль должен отличаться от текущего."
        updated = bcrypt.hashpw(new.encode(), bcrypt.gensalt(rounds=11, prefix=b"2b"))
        with tempfile.NamedTemporaryFile(dir=AUTH.parent, delete=False) as tmp:
            try:
                tmp.write(user + b":" + updated + b"\n")
                tmp.flush()
                os.fchmod(tmp.fileno(), 0o640)
                os.fsync(tmp.fileno())
                os.replace(tmp.name, AUTH)
            finally:
                Path(tmp.name).unlink(missing_ok=True)
    return None


def password_page(env, respond):
    page = PASSWORD_PAGE
    status = "200 OK"
    if env["REQUEST_METHOD"] == "POST":
        if env.get("HTTP_ORIGIN") != ORIGIN:
            respond("403 Forbidden", [])
            return []
        size = env.get("CONTENT_LENGTH") or ""
        if (env.get("CONTENT_TYPE") != "application/x-www-form-urlencoded"
                or not size.isdigit() or not 0 < int(size) <= 2048):
            respond("400 Bad Request", [])
            return []
        error = change_password(env["wsgi.input"].read(int(size)))
        if error:
            status = "400 Bad Request"
            page = page.replace("<!--message-->", f'<p role="alert">{escape(error)}</p>')
        else:
            page = page.split("<!--message-->")[0] + (
                '<p>Пароль сохранён. Войдите с новым паролем и логином movieq.</p>'
                '<a href="/">Открыть статистику →</a></section></html>')
    respond(status, [("Content-Type", "text/html; charset=utf-8")])
    return [page.encode()]


def app(env, respond):
    today = datetime.now(timezone.utc).date()
    route = (env["REQUEST_METHOD"], env["PATH_INFO"])
    if route[1] in ("/", "/password", "/sources", "/security"):
        result = second_factor.gate(env, respond, Path(DB).with_name("security.db"), AUTH, ORIGIN)
        if result is not None:
            return result
    if route in (("GET", "/v1/sources"), ("GET", "/sources"), ("POST", "/sources")):
        return sources.handle(env, respond, DB, ORIGIN)
    if route in (("GET", "/password"), ("POST", "/password")):
        return password_page(env, respond)
    if route == ("POST", "/v1/count"):
        size = env.get("CONTENT_LENGTH") or ""
        if env.get("CONTENT_TYPE") != "application/octet-stream" or not size.isdigit() or not 0 < int(size) <= 160:
            respond("400 Bad Request", [])
            return []
        body = env["wsgi.input"].read(int(size))
        ticket = protection.verify_report(body, env.get("HTTP_X_MOVIEQ_REPORT", ""))
        if ticket is None:
            respond("401 Unauthorized", [])
            return []
        ok = ingest(body, today, ticket)
        respond("204 No Content" if ok else "400 Bad Request", [])
        return []
    if route == ("GET", "/"):
        days = {f"days={n}": n for n in (1, 7, 30, 90)}.get(env["QUERY_STRING"], 7)
        page = dashboard(today, days)
        respond("200 OK", [("Content-Type", "text/html; charset=utf-8")])
        return [page]
    respond("404 Not Found", [])
    return []
