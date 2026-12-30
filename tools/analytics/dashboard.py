"""Aggregate counters with short-lived replay protection."""
import time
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
ORIGIN = "https://163.5.153.40:8443"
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
                            "voice": "Вызов голосового поиска", "search": "Поиск", "torrent": "Выбор раздачи",
                            "play": "Поток HDRezka готов", "favorite": "Изменение избранного",
                            "add": "В избранное · раздачи", "remove": "Из избранного · раздачи",
                            "handoff": "Передано в TorrServe", "frame": "Первый кадр HDRezka",
                            "switch": "Повторная подготовка потока", "early": "Ошибка до готовности",
                            "overflow": "Пропущено групп диагностики"}),
    "source": ("Поисковые запросы", {"HTML": "RuTracker", "RUTOR": "Rutor", "JACRED": "JacRed", "HD_REZKA": "HDRezka"}),
    "upgrade": ("Обновились до версии", {"unknown": "Версия неизвестна"}),
    "stage": ("Этапы по целевой версии", {}),
    "playback": ("HDRezka · восстановление", {}),
    "result": ("Итоги поиска по источникам", {}),
    "duration": ("Успешные поиски по времени", {}),
    "frame_time": ("До первого кадра HDRezka", BANDS),
    "update": ("Обновления", {"offer": "Предложено", "start": "Начата загрузка", "done": "APK скачан",
                              "upgraded": "Запуск после обновления", "failed": "Сбой загрузки", "cancel": "Загрузка прервана", "install": "Открыт установщик"}),
    "errors": ("Ошибки", {"search": "Поиск", "player": "Плеер HDRezka", "crash": "Необработанное исключение", "torrent": "TorrServe недоступен"}),
    "device": ("Впервые сообщили тип устройства", {
        "phone": "Смартфоны", "tablet": "Планшеты", "tv": "Телевизоры",
        "box": "ТВ-боксы и стики", "tvunknown": "ТВ или приставка", "other": "Прочие устройства"}),
    "version": ("Версии movieQ", {}), "android": ("Версии Android", {}),
    "region": ("Регион системы", REGION_NAMES),
    "search_time": ("Время поиска", BANDS),
    "load_time": ("Подготовка видео HDRezka", BANDS),
}


RESULTS = {"ok": "Найдено", "empty": "Пусто", "partial": "Неполная выдача",
           "error": "Ошибка", "cancel": "Прервано"}
SOURCES = {k.replace("_", ""): v for k, v in GROUPS["source"][1].items()}


def valid(key, bucket, count):
    limit = 100 if key in ("diag", "update", "stage") else 1000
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
    if key == "playback":
        operation, _, rest = bucket.partition(".")
        event, _, version = rest.partition(".")
        return operation in diagnostics.OPERATIONS and event in diagnostics.EVENTS and valid("version", version, 1)
    if key == "stage":
        stage, _, version = bucket.partition(".")
        return stage in GROUPS["update"][1] and stage != "upgraded" and valid("version", version, 1)
    if key in ("result", "duration"):
        source, _, value = bucket.partition(".")
        return source in SOURCES and value in (RESULTS if key == "result" else BANDS)
    if key in ("version", "upgrade"):
        return count == 1 and bool(re.fullmatch(r"[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?", bucket))
    return key in GROUPS and bucket in GROUPS[key][1]


def connect():
    db = sqlite3.connect(DB)
    db.execute("""CREATE TABLE IF NOT EXISTS totals (
        day TEXT, metric TEXT, bucket TEXT, n INTEGER,
        PRIMARY KEY(day,metric,bucket)) WITHOUT ROWID""")
    db.execute("CREATE TABLE IF NOT EXISTS receipts (id TEXT PRIMARY KEY, expires INTEGER NOT NULL) WITHOUT ROWID")
    db.execute("CREATE INDEX IF NOT EXISTS receipt_expiry ON receipts(expires)")
    db.execute("""CREATE TABLE IF NOT EXISTS traffic (
        minute INTEGER PRIMARY KEY, accepted INTEGER DEFAULT 0, repeated INTEGER DEFAULT 0,
        rejected INTEGER DEFAULT 0)""")
    return db


def traffic(db, outcome):
    minute = int(time.time() // 60)
    db.execute("DELETE FROM traffic WHERE minute <= ?", (minute - 1440,))
    db.execute("INSERT OR IGNORE INTO traffic(minute) VALUES (?)", (minute,))
    db.execute(f"UPDATE traffic SET {outcome}={outcome}+1 WHERE minute=?", (minute,))


def ingest(body, today, ticket=None):
    # The signed prefix identifies one immutable delivery, never an installation.
    receipt = re.match(rb"^([a-f0-9]{32})/", body)
    if receipt:
        body = body[receipt.end():]
    match = re.fullmatch(rb"([a-z_]+):([a-zA-Z0-9_.]+):([1-9][0-9]{0,4})", body)
    if not match:
        return False
    key, bucket, count = [s.decode("ascii") for s in match.groups()]
    if not valid(key, bucket, int(count)):
        return False
    with closing(connect()) as db, db:
        db.execute("BEGIN IMMEDIATE")
        if ticket is not None and not protection.reserve(db, ticket):
            return False
        now = int(time.time())
        db.execute("DELETE FROM receipts WHERE expires<=?", (now,))
        if receipt and db.execute("SELECT 1 FROM receipts WHERE id=?", (receipt[1],)).fetchone():
            traffic(db, "repeated")
            return True
        if key == "diag":
            if not db.execute("SELECT 1 FROM totals WHERE day=? AND metric='diag' AND bucket=?",
                              (today.isoformat(), bucket)).fetchone():
                if db.execute("SELECT count(*) FROM totals WHERE day=? AND metric='diag'",
                              (today.isoformat(),)).fetchone()[0] >= 1000:
                    return False
        if receipt:
            db.execute("INSERT INTO receipts VALUES (?,?)", (receipt[1], now + 7 * 86400))
        rows = [(key, bucket)]
        if key == "upgrade":
            rows += [("version", bucket), ("update", "upgraded")]
        elif key == "stage":
            rows.append(("update", bucket.partition(".")[0]))
        elif key == "duration":
            rows.append(("search_time", bucket.partition(".")[2]))
        db.executemany("""INSERT INTO totals VALUES (?,?,?,?)
            ON CONFLICT(day,metric,bucket) DO UPDATE SET n=n+excluded.n""",
            [(today.isoformat(), k, b, int(count)) for k, b in rows])
        traffic(db, "accepted")
        db.execute("DELETE FROM totals WHERE day < ?", ((today - timedelta(days=364)).isoformat(),))
    return True


def diagnostic_panel(db, start, days, query):
    # Filter before limiting the list, so a rare failure can still be found.
    params = [start.isoformat(), (start + timedelta(days=days - 1)).isoformat()]
    filters = []
    fields = []
    for key, label, pattern in (
            ("build", "Версия или сборка", r"[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?(?:[drc][1-9][0-9]{0,8})?"),
            ("stage", "Этап", r"[a-z]{1,12}"),
            ("code", "HTTP или Media3", r"[0-9]{3,4}"),
            ("api", "Android API", r"[0-9]{2}"),
            ("device", "Устройство", r"[a-z]{2,9}"),
            ("cause", "Причина", r"[a-z]{2,12}")):
        value = query.get(key, [""])[0]
        choices = {"stage": diagnostics.STAGES, "device": diagnostics.DEVICES, "cause": diagnostics.CAUSES}.get(key)
        if not re.fullmatch(pattern, value) or (choices and value not in choices):
            value = ""
        if value:
            if key == "build":
                filters.append("bucket GLOB ?")
                params.append(value + (".*" if re.search(r"[drc][0-9]+$", value) else "[drc][0-9]*.*"))
            elif key == "api":
                filters.append("bucket GLOB ?")
                params.append("*.e" + value + ".*")
            elif key == "device":
                filters.append("bucket GLOB ?")
                params.append("*.e??." + value + ".*")
            elif key in ("stage", "cause"):
                # Context tags can coincide with a stage name, such as jacred or rutor.
                db.create_function("diagnostic_field", 2, lambda bucket, index: bucket.split(".")[index])
                filters.append("diagnostic_field(bucket, ?) = ?")
                params.extend((3 if key == "stage" else 4, value))
            else:
                filters.append("(bucket || '.') GLOB ?")
                params.append("*." + value + ".*")
        if key in ("device", "cause"):
            options = "".join(f'<option value="{k}" {"selected" if k == value else ""}>{v}</option>'
                              for k, v in choices.items())
            fields.append(f'<select name="{key}" aria-label="{label}"><option value="">{label}</option>{options}</select>')
        elif key == "stage":
            options = "".join(f'<option value="{k}" {"selected" if k == value else ""}>{v[0]}</option>'
                              for k, v in diagnostics.STAGES.items())
            fields.append(f'<select name="stage" aria-label="Этап"><option value="">Все этапы</option>{options}</select>')
        else:
            fields.append(f'<input name="{key}" aria-label="{label}" placeholder="{label}" value="{escape(value)}">')
    clause = "".join(" AND " + f for f in filters)
    where = " FROM totals WHERE day BETWEEN ? AND ? AND metric='diag' " + clause
    rows = db.execute("SELECT bucket,sum(n),min(day),max(day)" + where
                      + " GROUP BY bucket ORDER BY 2 DESC,4 DESC LIMIT 101", params).fetchall()
    total, groups = db.execute("SELECT coalesce(sum(n),0),count(DISTINCT bucket)" + where, params).fetchone()
    form = (f'<form method="get" action="/"><input type="hidden" name="days" value="{days}">'
            + "".join(fields) + f'<button>Найти</button><a href="/?days={days}">Сбросить</a></form>')
    form += f"<p>Событий по фильтру — {total:,} · групп — {groups:,}</p>"
    if len(rows) > 100:
        form += "<small>Показаны 100 самых частых групп. Уточните фильтр.</small>"
    return diagnostics.render(rows[:100], form)


def activity_chart(start, days, series):
    peak = max((max(values) for values in series.values()), default=0)
    if not peak:
        return '<div class="empty">За этот период нет отчётов о запусках и поисках</div>'
    bars = []
    for offset in range(days):
        day = start + timedelta(days=offset)
        launches, searches = series.get(day.isoformat(), (0, 0))
        tip = f"{day:%d.%m} · запусков {launches} · поисков {searches}"
        bars.append(f'<div class="pair" title="{tip}" tabindex="0" data-tip="{tip}" role="img" aria-label="{tip}">'
                    f'<i style="height:{100*launches/peak:.2f}%"></i>'
                    f'<i style="height:{100*searches/peak:.2f}%"></i></div>')
    return f'<div class="scale">{peak:,}</div><div class="chart">{"".join(bars)}</div>'


def indicators(data):
    return (data["actions"].get("launch", 0), sum(data["source"].values()),
            data["update"].get("upgraded", 0),
            sum(data["errors"].values()) + data["update"].get("failed", 0))


def summary_cards(groups, previous):
    labels = ("Запуски", "Поиски", "Обновились¹", "Ошибки²")
    cards = []
    for label, now, old in zip(labels, indicators(groups), indicators(previous)):
        delta = f"{(now-old)*100/old:+.1f} %".replace(".", ",") if old else "Ранее — 0"
        cards.append(f'<article>{label}<strong>{now:,}</strong><small>{delta}</small></article>')
    return "".join(cards)


def playback_summary(data):
    grouped = {}
    for bucket, n in data.items():
        operation, event, version = bucket.split(".", 2)
        grouped.setdefault((version, operation), {})[event] = n
    rows = []
    for (version, operation), counts in sorted(grouped.items(), reverse=True):
        rows.append(f'<details><summary><b>{escape(version)} · {diagnostics.OPERATIONS[operation]}</b>'
                    f' · начато {counts.get("start", 0)} · отказов {counts.get("failed", 0)}</summary>')
        for key, label in diagnostics.EVENTS.items():
            if key in counts:
                rows.append(f'<div class="row"><span>{label}</span><b>{counts[key]:,}</b></div>')
        rows.append("</details>")
    return ('<section id="playback"><h2>HDRezka · восстановление</h2>'
            '<small>Операция может включать несколько попыток. Параметры учитываются отдельно от видео. '
            'Успех видео засчитывается по первому кадру. События могут поступать в разные дни.</small>'
            + "".join(rows) + "</section>")


def dashboard(today, days, query=None):
    start = today - timedelta(days=days - 1)
    groups = {key: {} for key in GROUPS}
    with closing(connect()) as db:
        for key, bucket, n in db.execute(
                "SELECT metric,bucket,sum(n) FROM totals WHERE day BETWEEN ? AND ? AND metric!='diag' GROUP BY metric,bucket ORDER BY 3 DESC",
                (start.isoformat(), today.isoformat())):
            groups[key][bucket] = n
        failures = diagnostic_panel(db, start, days, query or {})
        previous = {key: {} for key in ("actions", "source", "update", "errors")}
        for key, bucket, n in db.execute(
                "SELECT metric,bucket,sum(n) FROM totals WHERE day>=? AND day<? "
                "AND metric IN ('actions','source','update','errors') GROUP BY metric,bucket",
                ((start - timedelta(days=days)).isoformat(), start.isoformat())):
            previous[key][bucket] = n
        series = {day: (launch, search) for day, launch, search in db.execute(
            "SELECT day, sum(CASE WHEN metric='actions' THEN n ELSE 0 END), "
            "sum(CASE WHEN metric='source' THEN n ELSE 0 END) FROM totals WHERE day BETWEEN ? AND ? "
            "AND ((metric='actions' AND bucket='launch') OR metric='source') GROUP BY day",
            (start.isoformat(), today.isoformat()))}
        minute = int(time.time() // 60)
        last = db.execute("SELECT max(minute) FROM traffic WHERE accepted>0").fetchone()[0]
        accepted, repeated, rejected = db.execute(
            "SELECT sum(accepted),sum(repeated),sum(rejected) FROM traffic WHERE minute>?", (minute-60,)).fetchone()
        daily = db.execute("SELECT day,bucket,n FROM totals WHERE metric='version' AND day>=? ORDER BY day DESC,n DESC",
                           (start.isoformat(),)).fetchall()
    last_report = datetime.fromtimestamp(last*60, timezone.utc).strftime("%d.%m %H:%M UTC") if last and last > minute-1440 else "нет данных за сутки"
    unknown = groups["update"].get("upgraded", 0) - sum(groups["upgrade"].values())
    if unknown > 0:
        groups["upgrade"]["unknown"] = unknown
    groups["actions"].pop("search", None)
    cards = []
    for key, data in groups.items():
        if key == "playback":
            if data:
                cards.append(playback_summary(data))
            continue
        if key in ("duration", "stage", "result", "frame_time") and not data:
            continue
        name, labels = GROUPS[key]
        rows = ""
        total = sum(data.values())
        shares = key in ("version", "device", "region", "android", "load_time", "search_time", "frame_time", "source")
        maximum = total if shares else max(data.values(), default=1)
        for bucket, n in data.items():
            label = escape(labels.get(bucket, bucket))
            if key in ("result", "duration"):
                source, value = bucket.split(".")
                label = SOURCES[source] + " · " + (RESULTS if key == "result" else BANDS)[value]
            if key == "stage":
                stage, _, version = bucket.partition(".")
                label = version + " · " + GROUPS["update"][1][stage]
            if key == "region" and bucket in FLAGS:
                label = f'<img class="flag" alt="" width="24" height="18" src="data:image/svg+xml;base64,{FLAGS[bucket]}">{label}'
            value = f"{n:,}"
            if shares:
                share = f"{100 * n / total:.1f}".replace(".", ",")
                value += f" · {share} %"
            rows += f'<div class="row"><span>{label}</span><b>{value}</b></div><meter value="{n}" max="{maximum}"></meter>'
        if key == "device" and total:
            rows += f"<small>Всего за период — {total:,}. Тип определён приблизительно. Один отчёт на установку, включая ранее установленные копии после обновления.</small>"
        if key == "version" and total:
            rows += "<small>Отчёты за период. При смене версии учитываются обе.</small>"
            daily_peak = max(n for _, _, n in daily)
            rows += "<details><summary>По дням · UTC</summary>" + "".join(
                f'<div class="row"><span>{day} · {escape(v)}</span><b>{n}</b></div>'
                f'<meter value="{n}" max="{daily_peak}"></meter>' for day, v, n in daily) + "</details>"
        cards.append(f'<section id="{key}"><h2>{name}</h2>{rows or "<small>Нет отчётов</small>"}</section>')
    if not any(groups.values()):
        cards = ['<section class="intro"><h2>Пока нет данных за выбранный период</h2>'
                 '<p>После первого отчёта здесь появятся источники поиска, версии, устройства и регионы. '
                 'Если приложение уже используется, проверьте период и адрес сервера в установленной сборке.</p>'
                 '<a href="/sources">Настроить списки источников →</a></section>']
    bars = activity_chart(start, days, series)
    return TEMPLATE.format(last_report=last_report, accepted=accepted or 0, repeated=repeated or 0,
        rejected=rejected or 0, days=days, cards="".join(cards), bars=bars, empty="" if any(groups.values()) else "hidden", start=start, end=today, failures=failures,
        summary=summary_cards(groups, previous),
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
    if len(new.encode()) > 72 or not new.isprintable() or not new.strip():
        return "Введите непустой пароль из печатных символов длиной до 72 байт."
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
        if env.get("CONTENT_TYPE") != "application/octet-stream" or not size.isdigit() or not 0 < int(size) <= 192:
            respond("400 Bad Request", [])
            return []
        body = env["wsgi.input"].read(int(size))
        ticket = protection.verify_report(body, env.get("HTTP_X_MOVIEQ_REPORT", ""))
        if ticket is None:
            respond("401 Unauthorized", [])
            return []
        ok = ingest(body, today, ticket)
        if not ok:
            with closing(connect()) as db, db:
                traffic(db, "rejected")
        respond("204 No Content" if ok else "400 Bad Request", [])
        return []
    if route == ("GET", "/"):
        query = parse_qs(env["QUERY_STRING"])
        days = {str(n): n for n in (1, 7, 30, 90)}.get(query.get("days", [""])[0], 7)
        page = dashboard(today, days, query)
        respond("200 OK", [("Content-Type", "text/html; charset=utf-8")])
        return [page]
    respond("404 Not Found", [])
    return []
