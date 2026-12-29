"""Fixed codes only. No raw exceptions or network metadata."""
import re
from html import escape

STAGES = {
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
CAUSES = dict(timeout="Таймаут", dns="DNS", tls="TLS / сертификат", connect="Нет соединения",
              socket="Соединение прервано", http="Ошибка HTTP", eof="Неполный ответ",
              access="Доступ к источнику", format="Формат данных", io="Ввод-вывод",
              memory="OutOfMemoryError", null="NullPointerException", index="IndexOutOfBoundsException",
              state="IllegalStateException", arg="IllegalArgumentException", cast="ClassCastException",
              security="SecurityException", stack="StackOverflowError", missing="Нет обработчика", other="Другая причина")
FORMAT = re.compile(r"([0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?)([drc])([1-9][0-9]{0,8})\.([a-z]+)\.([a-z]+)"
                    r"\.(0|[45][0-9]{2})\.(0|[1-7][0-9]{3})((?:\.[0-9a-f]{8}x[0-9]{1,6}){0,5})")


def valid(bucket):
    m = FORMAT.fullmatch(bucket)
    return bool(m and m[4] in STAGES and m[5] in CAUSES and (m[7] == "0" or m[4] == "player"))


def render(rows, form=""):
    items = []
    for bucket, total, first, last in rows:
        if not valid(bucket):
            continue
        version, mode, build, stage, cause, http, media, frames = FORMAT.fullmatch(bucket).groups()
        label, hint = STAGES[stage]
        detail = CAUSES[cause]
        if http != "0":
            detail += " " + http
        if media != "0":
            detail += " · Media3 " + media
        kind = {"d": "Debug", "r": "Release", "c": "ReleaseCheck"}[mode]
        command = f"python tools/resolve_diagnostic.py diag:{bucket}"
        if mode == "r":
            command += f" --mapping build/distributions/{version}/mapping.txt"
        elif mode == "c":
            command += " --mapping app/build/outputs/mapping/releaseCheck/mapping.txt"
        trace = (f"<small>Кадров кода: {frames.count('.')} · Расшифровка на компьютере для этой сборки</small>"
                 f"<pre>{escape(command)}</pre>") if frames else "<small>Нет доступных кадров. Проверьте указанный этап.</small>"
        items.append(f'<details><summary><b>{total:,} × {label}</b> · {detail} · {version} #{build} {kind}</summary>'
                     f'<small>Получено за выбранный период · {first} — {last} UTC</small><p>{hint}</p>{trace}</details>')
    content = "".join(items) or "<p>Пока нет подробных отчётов за этот период.</p>"
    return ('<section class="diagnostics"><h2>Диагностика ошибок</h2>'
            '<small>Частые сбои сверху · раскройте строку для разбора. Эти события могут входить в общие счётчики.</small>'
            + form + content + '</section>')
