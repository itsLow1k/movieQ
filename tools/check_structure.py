"""Check Kotlin package paths and dependency direction in the Android module."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
errors = []
count = 0
for source_set in (ROOT / "app/src").iterdir():
    java = source_set / "java"
    if not java.is_dir():
        continue
    for path in java.rglob("*.kt"):
        count += 1
        text = path.read_text(encoding="utf-8-sig")
        package = re.search(r"^package ([\w.]+)$", text, re.M)
        expected = ".".join(path.relative_to(java).parts[:-1])
        if not package or package[1] != expected:
            errors.append(f"{path.relative_to(ROOT)}: package differs from directory")
        if source_set.name == "main":
            for imported in re.findall(r"^import ([\w.*]+)", text, re.M):
                if imported.startswith("ru.movieq.tv.debug."):
                    errors.append(f"{path.name}: debug dependency in production")
                if expected == "ru.movieq.tv.domain" or expected.startswith("ru.movieq.tv.domain."):
                    if imported.startswith(("android.", "androidx.", "ru.movieq.tv.ui.", "ru.movieq.tv.data.")):
                        errors.append(f"{path.name}: platform/data dependency in pure model or policy: {imported}")
                if expected == "ru.movieq.tv.data" or expected.startswith("ru.movieq.tv.data."):
                    if imported.startswith(("ru.movieq.tv.ui.", "ru.movieq.tv.di.")):
                        errors.append(f"{path.name}: data dependency on UI or dependency assembly: {imported}")
if errors:
    raise SystemExit("\n".join(errors))
print(f"Structure OK: {count} Kotlin files, package paths and dependency direction checked")
