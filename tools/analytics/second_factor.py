"""TOTP for the sole administrator, after the nginx Basic Auth check."""
import base64
import hashlib
import hmac
import io
import re
import secrets
import sqlite3
import time
from contextlib import closing
from http.cookies import CookieError, SimpleCookie
from pathlib import Path
from urllib.parse import parse_qs

import pyotp
import qrcode

TEMPLATE = Path(__file__).with_name("security.html").read_text(encoding="utf-8")
COOKIE = "__Host-movieq"
LIFETIME = 8 * 3600


def cookie_header(token="", seconds=0):
    return ("Set-Cookie", f"{COOKIE}={token}; Path=/; Max-Age={seconds}; Secure; HttpOnly; SameSite=Strict")


def redirect(respond, target, headers=()):
    respond("303 See Other", [("Location", target), *headers])
    return []


def token_id(token, auth):
    return hashlib.sha256(token.encode() + auth.read_bytes()).hexdigest()


def read_code(env, origin):
    if env.get("HTTP_ORIGIN") != origin:
        return None
    size = env.get("CONTENT_LENGTH") or ""
    if (env.get("CONTENT_TYPE") != "application/x-www-form-urlencoded" or
            not size.isdigit() or not 0 < int(size) <= 256):
        return None
    try:
        form = parse_qs(env["wsgi.input"].read(int(size)).decode("ascii"), strict_parsing=True, max_num_fields=2)
        return form.get("action", [""])[0], form.get("code", [""])[0]
    except ValueError:
        return None


def gate(env, respond, path, auth, origin):
    now = int(time.time())
    security = env["PATH_INFO"] == "/security"
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS otp (
            id INTEGER PRIMARY KEY, secret TEXT, enabled INTEGER, last_step INTEGER,
            created INTEGER, failures INTEGER, retry INTEGER)""")
        db.execute("CREATE TABLE IF NOT EXISTS sessions (digest TEXT PRIMARY KEY, expiry INTEGER)")
        if security:
            db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT secret,enabled,last_step,created,failures,retry FROM otp WHERE id=1").fetchone()
        if not security and (not row or not row[1]):
            return None
        if not row or (not row[1] and row[3] < now - 600):
            row = (pyotp.random_base32(), 0, -1, now, 0, 0)
            db.execute("INSERT OR REPLACE INTO otp VALUES (1,?,?,?,?,?,?)", row)
        secret, enabled, last, _, failures, retry = row
        cookies = SimpleCookie()
        try:
            cookies.load(env.get("HTTP_COOKIE", ""))
        except (ValueError, KeyError, CookieError):
            cookies.clear()
        token = cookies[COOKIE].value if COOKIE in cookies else ""
        digest = token_id(token, auth) if re.fullmatch("[a-f0-9]{64}", token) else ""
        active = enabled and digest and db.execute(
            "SELECT 1 FROM sessions WHERE digest=? AND expiry>?", (digest, now)).fetchone()
        if not security:
            if active:
                return None
            return redirect(respond, "/security")
        db.execute("DELETE FROM sessions WHERE expiry<=?", (now,))
        otp = pyotp.TOTP(secret)
        notice = ""
        if env["REQUEST_METHOD"] == "POST":
            fields = read_code(env, origin)
            if not fields:
                respond("403 Forbidden", [])
                return []
            action, code = fields
            if action == "logout":
                db.execute("DELETE FROM sessions WHERE digest=?", (digest,))
                return redirect(respond, "/security", [cookie_header()])
            expected = "disable" if active else ("login" if enabled else "enable")
            if action != expected or now < retry:
                notice = "Проверьте состояние входа. После нескольких ошибок подождите минуту."
            else:
                step = now // 30
                matched = next((s for s in (step, step - 1, step + 1)
                                if s > last and re.fullmatch("[0-9]{6}", code)
                                and hmac.compare_digest(code, otp.at(s * 30))), None)
                if matched is None:
                    db.execute("UPDATE otp SET failures=?,retry=? WHERE id=1",
                               ((failures + 1) % 5, now + 60 if failures >= 4 else 0))
                    notice = "Код неверный или уже использован. Дождитесь следующего кода."
                elif action == "disable":
                    db.execute("DELETE FROM sessions")
                    db.execute("DELETE FROM otp")
                    return redirect(respond, "/", [cookie_header()])
                else:
                    db.execute("UPDATE otp SET enabled=1,last_step=?,failures=0,retry=0 WHERE id=1", (matched,))
                    fresh = secrets.token_hex(32)
                    db.execute("INSERT INTO sessions VALUES (?,?)", (token_id(fresh, auth), now + LIFETIME))
                    return redirect(respond, "/", [cookie_header(fresh, LIFETIME)])
        if not enabled:
            image = io.BytesIO()
            uri = otp.provisioning_uri(name="movieq", issuer_name="movieQ")
            qrcode.make(uri).save(image, format="PNG")
            data = base64.b64encode(image.getvalue()).decode()
            intro = ('<p>Добавьте аккаунт в приложение-аутентификатор. Отсканируйте QR-код или введите ключ вручную. '
                     'Не передавайте ключ другим людям. Настройка действует 10 минут.</p>'
                     f'<img alt="QR-код для аутентификатора" src="data:image/png;base64,{data}"><code>{secret}</code>'
                     '<p>Защита включится после подтверждения первого кода.</p>')
            action, label = "enable", "Включить защиту"
        elif not active:
            intro = "<p>Введите код из приложения-аутентификатора. Вход действует 8 часов.</p>"
            action, label = "login", "Войти"
        else:
            intro = ('<p>Защита включена. Для входа нужны пароль и одноразовый код.</p>'
                     '<form method="post" action="/security"><button name="action" value="logout">Завершить сеанс второго фактора</button></form>'
                     '<p>Для отключения защиты введите новый код из аутентификатора.</p>')
            action, label = "disable", "Отключить защиту"
        page = TEMPLATE.format(intro=intro, notice=notice, label=label, action=action,
                               back='<a href="/">← Статистика</a>' if active or not enabled else "")
        respond("200 OK", [("Content-Type", "text/html; charset=utf-8")])
        return [page.encode()]
