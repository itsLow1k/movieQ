"""Fixed codes only. No raw exceptions or network metadata."""
import re
from html import escape

STAGES = {
    "auth": ("Авторизация", "Проверьте этап входа, загрузку WebView и локальную сессию."),
    "speech": ("Голосовой поиск", "Проверьте доступность службы распознавания и микрофона."),
    "probe": ("Проверка соединения", "Проверка источника или TorrServer завершилась неудачно."),
    "torrapp": ("TorrServe · приложение", "Проверьте загрузку APK или доступность приложения."),
    "preferences": ("Настройки", "Проверьте доступ к локальным настройкам."),
    "crash": ("Вылет", "Определите место сбоя по первому доступному кадру."),
    "web": ("RuTracker · WebView", "Проверьте загрузку страницы, обработку JS и проверку доступа."),
    "pages": ("RuTracker · страницы", "Проверьте таймаут и загрузку следующих страниц в RuTrackerWebSearch."),
    "rutor": ("Rutor · поиск", "Проверьте разбор выдачи и выбор резервного зеркала в RutorClient."),
    "jacred": ("JacRed · поиск", "Проверьте HTTP-ответ и формат Results в JacRedClient."),
    "rezka": ("HDRezka · поиск", "Проверьте поисковую выдачу и обработку зеркал в HdRezkaClient."),
    "title": ("HDRezka · карточка", "Проверьте загрузку карточки и параметров в HdRezkaActivity.load."),
    "stream": ("HDRezka · поток", "Проверьте получение потока при смене серии или озвучки."),
    "player": ("HDRezka · плеер", "Сопоставьте код Media3 с PlaybackException и проверьте восстановление потока."),
    "torrent": ("TorrServe · подготовка", "Проверьте подготовку файла, magnet и таймаут в TorrServerController."),
    "handoff": ("TorrServe · запуск", "Проверьте обработчик Intent и доступность внешнего приложения."),
    "check": ("Обновление · проверка", "Проверьте запрос списка выпусков и разбор ответа GitHub."),
    "download": ("Обновление · APK", "Проверьте загрузку и валидацию APK в MovieQRelease."),
    "install": ("Обновление · установка", "Проверьте запуск установщика Android в AppUpdateSettings."),
    "storage": ("Данные приложения", "Проверьте операцию хранения в MovieQViewModel и соответствующем репозитории."),
    "library": ("Библиотека", "Проверьте запись и чтение записей библиотеки."),
}
CAUSES = dict(disk="Нет места", database="Ошибка SQLite", file="Файл недоступен",
              linkage="Несовместимость кода", permission="Нет разрешения", timeout="Таймаут", dns="DNS", tls="TLS / сертификат", connect="Нет соединения",
              socket="Соединение прервано", http="Ошибка HTTP", eof="Неполный ответ",
              access="Доступ к источнику", format="Формат данных", io="Ввод-вывод",
              memory="OutOfMemoryError", null="NullPointerException", index="IndexOutOfBoundsException",
              state="IllegalStateException", arg="IllegalArgumentException", cast="ClassCastException",
              security="SecurityException", stack="StackOverflowError", missing="Нет обработчика", other="Другая причина")
DEVICES = dict(phone="Телефон", tablet="Планшет", tv="Телевизор", box="Приставка",
               tvunknown="ТВ или приставка", other="Другое устройство")
POINTS = dict(none="", read="Чтение", write="Запись", clear="Очистка", session="Сессия",
              history="История", settings="Настройки", favorite="Избранное", local="Локальный TorrServer",
              remote="Удалённый TorrServer", tracker="RuTracker", jacred="JacRed", rutor="Rutor", rezka="HDRezka",
              create="Создание", load="Открытие", inspect="Проверка страницы", credentials="Чтение данных входа",
              prefill="Заполнение формы", auto="При запуске", manual="Вручную", size="Размер APK",
              hash="Целостность APK", package="Пакет APK", version="Версия APK", sdk="Совместимость Android",
              folder="Папка обновления", save="Сохранение файла", network="Сеть", audio="Микрофон",
              busy="Служба занята", service="Служба распознавания", permission="Нет разрешения",
              fallback="Переход на magnet", fetch="Загрузка", render="Отрисовка", webview="WebView",
              probe="Проверка", redirect="Перенаправление", format="Формат", hlsend="HLS завершился до готовности")
OPERATIONS = dict(lookup="Параметры фильма", voiceurl="Параметры озвучки", episodeurl="Параметры серии",
                  open="Открытие видео", voice="Смена озвучки", episode="Смена серии",
                  quality="Смена качества", playing="Во время просмотра")
EVENTS = dict(start="Начато", retry="С повтором", attempt="Повторных попыток", ready="Без повтора",
              recovered="Восстановлено", exhausted="Ссылки исчерпаны", rollback="Вернулся прежний поток",
              failed="Итоговый отказ", cancel="Прервано")
FORMAT = re.compile(r"([0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?)([drc])([1-9][0-9]{0,8})\.([a-z]+)\.([a-z]+)"
                    r"\.(0|[45][0-9]{2})\.(0|[1-7][0-9]{3})"
                    r"(?:\.e([0-9]{2})\.([a-z]+)\.(main|worker)\.(boot|active|long)\.([a-z]+))?"
                    r"(?:\.p([a-z]+)\.([lrfq][hmou][nbfs][xadl][0-3][0-3][fmso]))?"
                    r"((?:\.[0-9a-f]{8}x[0-9]{1,6}){0,5})")


def valid(bucket):
    m = FORMAT.fullmatch(bucket)
    return bool(m and len(bucket) <= 140 and m[4] in STAGES and m[5] in CAUSES
                and (m[7] == "0" or m[4] == "player")
                and (not m[8] or (m[9] in DEVICES and m[12] in POINTS))
                and (not m[13] or (m[13] in OPERATIONS and m[4] in ("stream", "player"))))


def context_text(m):
    info = []
    if m[8]:
        info += [DEVICES[m[9]], "Android API " + m[8],
                 "главный поток" if m[10] == "main" else "фоновый поток",
                 dict(boot="первые 30 с", active="30 с – 10 мин", long="от 10 мин")[m[11]], POINTS[m[12]]]
    if m[13]:
        phase, fmt, action, wait, remaining, tried, elapsed = m[14]
        info += [OPERATIONS[m[13]], dict(l="до готовности", r="до первого кадра", f="после первого кадра",
                                       q="запрос параметров")[phase],
                 dict(h="HLS", m="MP4", o="другой формат", u="")[fmt],
                 dict(n="повтор", b="возврат к прошлому потоку", f="отказ", s="успех")[action],
                 dict(x="", a="без Retry-After", d="Retry-After до 5 с", l="Retry-After более 5 с")[wait],
                 "повторов до сбоя — " + ("3+" if tried == "3" else tried),
                 "резервных ссылок — " + ("3+" if remaining == "3" else remaining) if phase != "q" else "",
                 dict(f="до 1 с", m="1–3 с", s="3–10 с", o="от 10 с")[elapsed]]
    return " · ".join(filter(None, info))


def render(rows, form=""):
    items = []
    for bucket, total, first, last in rows:
        if not valid(bucket):
            continue
        match = FORMAT.fullmatch(bucket)
        version, mode, build, stage, cause, http, media = match.groups()[:7]
        frames = match[15]
        context = context_text(match)
        label, hint = STAGES[stage]
        detail = CAUSES[cause]
        if http != "0":
            detail += " " + http
        if http == "503":
            detail += " · сервис временно недоступен"
        if media != "0":
            detail += " · Media3 " + media
            if media == "3001":
                detail += " · ошибка разбора контейнера"
        kind = {"d": "Debug", "r": "Release", "c": "ReleaseCheck"}[mode]
        command = f"python tools/resolve_diagnostic.py diag:{bucket}"
        if mode == "r":
            command += f" --mapping build/distributions/{version}/mapping.txt"
        elif mode == "c":
            command += " --mapping app/build/outputs/mapping/releaseCheck/mapping.txt"
        trace = (f"<small>Кадров кода: {frames.count('.')} · Расшифровка на компьютере для этой сборки</small>"
                 f"<pre>{escape(command)}</pre>") if frames else "<small>Нет доступных кадров. Проверьте указанный этап.</small>"
        items.append(f'<details><summary><b>{total:,} × {label}</b> · {detail} · {version} #{build} {kind}</summary>'
                     f'<small>Получено за выбранный период · {first} — {last} UTC</small><p>{escape(context)}</p><p>{hint}</p>{trace}</details>')
    content = "".join(items) or "<p>Пока нет подробных отчётов за этот период.</p>"
    return ('<section class="diagnostics"><h2>Диагностика ошибок</h2>'
            '<small>Частые сбои сверху · раскройте строку для разбора. Включены сбои отдельных попыток. Их количество не равно числу окончательных отказов.</small>'
            + form + content + '</section>')
