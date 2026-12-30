import tempfile
import hmac
import time
import secrets
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
import protection
from urllib.parse import urlencode
from io import BytesIO
import bcrypt
import unittest
from datetime import date, timedelta
from pathlib import Path
from unittest.mock import patch
from contextlib import closing

import dashboard as d


class StatsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        for obj, attr, value in ((protection, "KEYS", root), (d, "DB", str(root / "test.db"))):
            ctx = patch.object(obj, attr, value)
            ctx.start()
            self.addCleanup(ctx.stop)
        (root / "reports.key").write_text("00" * 32)
        (root / "sources.pem").write_bytes(ec.generate_private_key(ec.SECP256R1()).private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))

    def signed(self, body, age=0):
        minute = int(time.time() // 60) - age
        nonce = secrets.token_hex(16)
        msg = f"POST\n/v1/count\n{minute}\n{nonce}\n".encode() + body
        return f"v1.{minute}.{nonce}." + hmac.digest(bytes(32), msg, "sha256").hex()

    def test_extended_diagnostics_and_recovery(self):
        day = date.today()
        report = b"diag:1.3.4r20.player.io.0.3001.e35.tv.main.active.hlsend.popen.lhnx20s.abcdef01x55:1"
        for body in (report, b"diag:1.3.4r20.auth.dns.0.0.e30.phone.worker.boot.load:1",
                     b"playback:open.start.1.3.4:3", b"playback:open.recovered.1.3.4:1",
                     b"playback:open.failed.1.3.4:1"):
            self.assertTrue(d.ingest(body, day))
        for bad in (report.replace(b"tv.", b"model."), report.replace(b"hlsend", b"secret"),
                    report.replace(b"lhnx20s", b"1234567"), b"playback:open.private.1.3.4:1"):
            self.assertFalse(d.ingest(bad, day))
        for key, value in (("device", "tv"), ("api", "35"), ("cause", "io"), ("code", "3001")):
            page = d.dashboard(day, 1, {key: [value]}).decode()
            self.assertIn("Android API 35", page)
            self.assertNotIn("Android API 30", page)
            self.assertIn("резервных ссылок — 2", page)
            self.assertIn("HLS завершился до готовности", page)
            self.assertIn("Восстановлено</span><b>1", page)
            self.assertIn("начато 3 · отказов 1", page)

    def test_stage_filter_does_not_match_another_stages_context(self):
        day = date.today()
        self.assertTrue(d.ingest(b"diag:1.3.4r20.probe.dns.0.0.e34.box.main.boot.jacred:8", day))
        self.assertTrue(d.ingest(b"diag:1.3.4r20.jacred.http.503.0:2", day))
        page = d.dashboard(day, 1, {"stage": ["jacred"]}).decode()
        self.assertIn("Событий по фильтру — 2 · групп — 1", page)
        self.assertNotIn("Android API 34", page)

    def test_installation_shares(self):
        day = date(2026, 12, 28)
        for bucket in ("phone", "tablet", "tv", "box", "tvunknown", "other"):
            self.assertTrue(d.valid("device", bucket, 1))
        for bad in (b"device:phone:2", b"device:Pixel:1", b"device:tv.RU:1"):
            self.assertFalse(d.ingest(bad, day))
        self.assertTrue(d.ingest(b"device:phone:1", day - timedelta(days=1)))
        for body in (b"device:tv:1", b"device:box:1", b"device:box:1", b"actions:launch:99"):
            self.assertTrue(d.ingest(body, day))
        page = d.dashboard(day, 1).decode()
        self.assertIn("Телевизоры</span><b>1 · 33,3 %", page)
        self.assertIn('2 · 66,7 %</b></div><meter value="2" max="3"', page)
        self.assertIn("1 · 25,0 %", d.dashboard(day, 7).decode())

    def test_upgrade_with_lost_ack_and_legacy_event(self):
        day = date.today()
        body = b"a"*32 + b"/upgrade:1.3.1b:1"
        for _ in range(2):
            token = protection.verify_report(body, self.signed(body))
            self.assertTrue(d.ingest(body, day, token))
        self.assertTrue(d.ingest(b"update:upgraded:1", day))
        self.assertTrue(d.ingest(b"version:1.3.0:1", day))
        with closing(d.connect()) as db:
            self.assertEqual(dict(db.execute("SELECT bucket,n FROM totals WHERE metric='version'")),
                             {"1.3.0":1, "1.3.1b":1})
            self.assertEqual(db.execute("SELECT sum(accepted),sum(repeated) FROM traffic").fetchone(), (3,1))
        page = d.dashboard(day, 1).decode()
        self.assertIn("Обновились¹<strong>2", page)
        self.assertIn("Версия неизвестна</span><b>1", page)
        self.assertNotIn("Версия неизвестна", d.dashboard(day + timedelta(days=1), 1).decode())
        self.assertFalse(d.ingest(b"upgrade:1.3.1b:2", day))

    def test_new_and_legacy_counters(self):
        day = date.today()
        for body in (b"source:HD_REZKA:3", b"result:HDREZKA.empty:1", b"duration:HDREZKA.fast:2",
                     b"stage:failed.1.3.1b:2", b"frame_time:long:1", b"actions:handoff:1"):
            self.assertTrue(d.ingest(body, day))
        for bad in (b"stage:upgraded.1.2.3:1", b"stage:failed.bad:1", b"result:secret.empty:1",
                    b"source:HD_REZKA_user:1", b"duration:HTML.secret:1"):
            self.assertFalse(d.ingest(bad, day))
        page = d.dashboard(day, 7).decode()
        for label in ("Поиски<strong>3", "Ошибки²<strong>2", "HDRezka · Пусто",
                      "1.3.1b · Сбой загрузки", "HDRezka · До 1 с"):
            self.assertIn(label, page)

    def test_replay(self):
        body = b"actions:launch:1"
        header = self.signed(body)
        for payload, token, status in ((body, "", "401"), (body, self.signed(body, 6), "401"),
                (body, self.signed(body, -7), "401"), (body+b"0", header, "401"),
                (body, header, "204"), (body, header, "400")):
            d.app({"REQUEST_METHOD":"POST", "PATH_INFO":"/v1/count", "CONTENT_TYPE":"application/octet-stream",
                   "CONTENT_LENGTH":str(len(payload)), "wsgi.input":BytesIO(payload), "HTTP_X_MOVIEQ_REPORT":token},
                  lambda result, headers: self.assertEqual(status, result[:3]))
        with closing(d.connect()) as db:
            self.assertEqual(db.execute("SELECT sum(n) FROM totals").fetchone()[0], 1)
        self.assertFalse(d.valid("update", "upgraded", 2))
        self.assertFalse(d.valid("actions", "launch", 1001))

    def test_diagnostics(self):
        day = date(2026, 12, 28)
        with tempfile.TemporaryDirectory() as tmp, patch.object(d, "DB", str(Path(tmp) / "test.db")):
            body = b"diag:1.2.5r14.player.http.403.2004" + b".abcdef01x300" * 5 + b":2"
            for bad in (body.replace(b"player", b"secret"), body.replace(b"403", b"999"),
                        body.replace(b"abcdef01", b"username"), body + b"\n",
                        body.replace(b":2", b".abcdef01x500:2"), b"diag:1.2.5d14.crash.other.0.0.token:1"):
                self.assertFalse(d.ingest(bad, day))
            for _ in range(2):
                result = []
                d.app({"REQUEST_METHOD": "POST", "PATH_INFO": "/v1/count",
                       "CONTENT_TYPE": "application/octet-stream", "CONTENT_LENGTH": str(len(body)),
                       "HTTP_X_MOVIEQ_REPORT": self.signed(body), "wsgi.input": BytesIO(body)}, lambda status, headers: result.append(status))
                self.assertEqual(result, ["204 No Content"])
            page = d.dashboard(d.datetime.now(d.timezone.utc).date(), 7).decode()
            self.assertIn("4 × HDRezka", page)
            self.assertIn("Media3 2004", page)
            self.assertIn("resolve_diagnostic.py", page)
            self.assertNotIn("resolve_diagnostic.py", d.dashboard(d.datetime.now(d.timezone.utc).date() + timedelta(days=8), 7).decode())

    def test_filters_before_limit(self):
        day = date.today()
        for n in range(101):
            self.assertTrue(d.ingest(f"diag:1.3.10r18.crash.other.0.0.abcdef01x{n}:2".encode(), day))
        self.assertTrue(d.ingest(b"diag:1.3.1br17.player.http.403.2004:1", day))
        self.assertIn("100 самых частых", d.dashboard(day, 1).decode())
        for field, term in (("build","1.3.1b"), ("build","1.3.1br17"), ("stage","player"), ("code","403"), ("code","2004")):
            page = d.dashboard(day, 1, {field:[term]}).decode()
            self.assertIn("Media3 2004", page)
            self.assertNotIn("100 самых частых", page)
        self.assertNotIn("Media3 2004", d.dashboard(day, 1, {"build":["1.3.1"]}).decode())

    def test_source_lists(self):
        import json
        import sources
        with tempfile.TemporaryDirectory() as tmp, patch.object(d, "DB", str(Path(tmp) / "test.db")):
            def request(path, status, form=None, origin=d.ORIGIN):
                body = urlencode(form).encode() if form else b""
                env = {"REQUEST_METHOD": "POST" if form else "GET", "PATH_INFO": path,
                       "CONTENT_TYPE": "application/x-www-form-urlencoded", "CONTENT_LENGTH": str(len(body)),
                       "HTTP_ORIGIN": origin, "wsgi.input": BytesIO(body)}
                return b"".join(d.app(env, lambda result, headers: self.assertEqual(status, result[:3])))
            form = dict.fromkeys(sources.LABELS, "")
            self.assertEqual(json.loads(request("/v1/sources", "200")), dict.fromkeys(form, []))
            form.update(revision="0", rutor="A.example\nhttps://a.example/\nb.example")
            request("/sources", "403", form, "https://foreign.example")
            request("/sources", "303", form)
            request("/sources", "400", form)
            form.update(revision="1", rutor="")
            for address in ("http://a.example", "a.example?key=123", "user@a.example", "127.0.0.1",
                            "router.local", "a.example/path", "\n".join(f"s{i}.example" for i in range(33))):
                request("/sources", "400", dict(form, jacred=address))
            self.assertEqual(json.loads(request("/v1/sources", "200"))["rutor"],
                             ["https://a.example", "https://b.example"])
            request("/sources", "303", form)
            self.assertEqual(json.loads(request("/v1/sources", "200"))["rutor"], [])

    def test_second_factor(self):
        import pyotp
        import sqlite3
        auth = Path(d.DB).with_name("htpasswd")
        auth.write_bytes(b"fixture")
        cookie = ""

        def request(path, status, action="", code="", origin=d.ORIGIN):
            nonlocal cookie
            data = urlencode(dict(action=action, code=code)).encode()
            env = {"REQUEST_METHOD": "POST" if action else "GET", "PATH_INFO": path, "QUERY_STRING": "",
                   "CONTENT_TYPE": "application/x-www-form-urlencoded", "CONTENT_LENGTH": str(len(data)),
                   "HTTP_ORIGIN": origin, "HTTP_COOKIE": cookie, "wsgi.input": BytesIO(data)}
            def respond(result, headers):
                nonlocal cookie
                self.assertEqual(status, result[:3])
                if "Set-Cookie" in dict(headers):
                    cookie = dict(headers)["Set-Cookie"].split(";")[0]
            return b"".join(d.app(env, respond))

        with patch.object(d, "AUTH", auth), patch("time.time", return_value=1800000000) as clock:
            self.assertIn(b"data:image/png", request("/security", "200"))
            with closing(sqlite3.connect(auth.with_name("security.db"))) as db:
                otp = pyotp.TOTP(db.execute("SELECT secret FROM otp").fetchone()[0])
            code = otp.at(clock())
            request("/security", "403", "enable", code, "https://foreign.example")
            request("/security", "303", "enable", code)
            request("/", "200")
            request("/security", "303", "logout")
            for path in ("/", "/password", "/sources"):
                request(path, "303")
            request("/security", "200", "login", code)
            request("/", "303")
            clock.return_value += 30
            request("/security", "303", "login", otp.at(clock()))
            request("/", "200")
            auth.write_bytes(b"changed")
            request("/", "303")
            clock.return_value += 30
            request("/security", "303", "login", otp.at(clock()))
            clock.return_value += 30
            request("/security", "303", "disable", otp.at(clock()))
            request("/", "200")

    def test_password_change(self):
        old, new = "example-old-password", "новый-пароль-42"
        def form(current, password, confirm):
            return urlencode(dict(current=current, new=password, confirm=confirm)).encode()
        with tempfile.TemporaryDirectory() as tmp, patch.object(d, "AUTH", Path(tmp) / "htpasswd"):
            initial = b"movieq:" + bcrypt.hashpw(old.encode(), bcrypt.gensalt(4)) + b"\n"
            d.AUTH.write_bytes(initial)
            for body in (form("bad", new, new), form(old, new, old), form(old, old, old),
                         form(old, "", ""), form(old, "   ", "   "), form(old, "я"*37, "я"*37)):
                self.assertTrue(d.change_password(body))
                self.assertEqual(d.AUTH.read_bytes(), initial)
            body = form(old, new, new)
            statuses = []
            d.app({"REQUEST_METHOD": "POST", "PATH_INFO": "/password",
                   "CONTENT_TYPE": "application/x-www-form-urlencoded", "CONTENT_LENGTH": str(len(body)),
                   "HTTP_ORIGIN": "https://example.org", "wsgi.input": BytesIO(body)},
                  lambda status, headers: statuses.append(status))
            self.assertEqual(statuses, ["403 Forbidden"])
            self.assertEqual(d.AUTH.read_bytes(), initial)
            self.assertIsNone(d.change_password(body))
            self.assertTrue(d.change_password(body))
            self.assertTrue(bcrypt.checkpw(new.encode(), d.AUTH.read_bytes().strip().split(b":")[1]))
            self.assertNotIn("minlength=", d.PASSWORD_PAGE)
            short = form(new, "mini", "mini")
            result = d.app({"REQUEST_METHOD": "POST", "PATH_INFO": "/password",
                            "CONTENT_TYPE": "application/x-www-form-urlencoded", "CONTENT_LENGTH": str(len(short)),
                            "HTTP_ORIGIN": d.ORIGIN, "wsgi.input": BytesIO(short)},
                           lambda status, headers: statuses.append(status))
            self.assertEqual(statuses[-1], "200 OK")
            self.assertIn("Пароль сохранён", b"".join(result).decode())
            self.assertTrue(bcrypt.checkpw(b"mini", d.AUTH.read_bytes().strip().split(b":")[1]))

    def test_only_totals(self):
        day = date(2026, 12, 28)
        with tempfile.TemporaryDirectory() as tmp, patch.object(d, "DB", str(Path(tmp) / "test.db")):
            for body in (b"actions:launch:0", b"actions:unknown:1", b"region:RU:2",
                         b"version:192.168.1.1:1", b"android:14:2", b"actions:search:10001",
                         b"actions:search:1\n", b"query:test:1"):
                self.assertFalse(d.ingest(body, day))
            for body in (b"actions:search:4", b"actions:search:3", b"region:RU:1"):
                self.assertTrue(d.ingest(body, day))
            with closing(d.connect()) as db:
                self.assertEqual(db.execute("SELECT * FROM totals ORDER BY metric").fetchall(),
                                 [(day.isoformat(), "actions", "search", 7), (day.isoformat(), "region", "RU", 1)])
            page = d.dashboard(day, 7).decode()
            self.assertIn(f'data:image/svg+xml;base64,{d.FLAGS["RU"]}">Россия</span><b>1 · 100,0 %</b>', page)
            d.ingest(b"actions:launch:1", day + timedelta(days=365))
            with closing(d.connect()) as db:
                self.assertEqual(db.execute("SELECT count(*) FROM totals").fetchone()[0], 1)

    def test_regions_shown_separately_for_selected_period(self):
        day = date(2026, 12, 28)
        for offset in range(5):
            self.assertTrue(d.ingest(b"region:RU:1", day - timedelta(days=offset)))
        self.assertTrue(d.ingest(b"region:BY:1", day))
        self.assertTrue(d.ingest(b"region:KZ:1", day - timedelta(days=7)))
        page = d.dashboard(day, 7).decode()
        self.assertIn('>Россия</span><b>5 · 83,3 %</b>', page)
        self.assertIn(f'data:image/svg+xml;base64,{d.FLAGS["BY"]}">Беларусь</span><b>1 · 16,7 %</b>', page)
        self.assertNotIn("Другие", page)
        self.assertNotIn("Казахстан", page)
        self.assertIn(">Казахстан</span><b>1 · 14,3 %</b>", d.dashboard(day, 30).decode())

    def test_activity_periods(self):
        day = date(2026, 12, 30)
        self.assertIn("Пока нет данных", d.dashboard(day, 7).decode())
        for body, offset in [(b"actions:launch:2", 7), (b"actions:launch:3", 0),
                             (b"source:HTML:5", 0), (b"source:RUTOR:3", 0),
                             (b"actions:launch:12", 14)]:
            self.assertTrue(d.ingest(body, day - timedelta(days=offset)))
        page = d.dashboard(day, 7).decode()
        self.assertIn("Запуски<strong>3</strong><small>+50,0 %", page)
        self.assertIn("30.12 · запусков 3 · поисков 8", page)
        self.assertEqual(page.count('class="pair"'), 7)
        self.assertNotIn("Пока нет данных", page)
