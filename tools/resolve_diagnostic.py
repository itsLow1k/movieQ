"""Resolve movieQ diagnostic locations offline using matching sources or an R8 mapping."""
import argparse
import re
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
METHOD = re.compile(r"(?:(\d+):(\d+):)?\S+ (\S+)\([^)]*\)(?::(\d+)(?::(\d+))?)?$")


def code(symbol):
    return f"{zlib.crc32(symbol.encode()):08x}"


def resolve_release(path, frames):
    """Report all matching inline ranges. Do not silently choose between ambiguous candidates."""
    matches = {frame: [] for frame in frames}
    targets = {key for key, _ in frames}
    owner = renamed = filename = None
    with path.open(encoding="utf-8") as mapping:
        for line in mapping:
            if not line.startswith((" ", "#")) and " -> " in line and line.rstrip().endswith(":"):
                owner, renamed = line.rstrip()[:-1].split(" -> ", 1)
                filename = None
            elif line.startswith('# {"id":"sourceFile"') and '"fileName":"' in line:
                filename = line.split('"fileName":"', 1)[1].split('"', 1)[0]
            elif renamed and line.startswith("    ") and "(" in line and " -> " in line:
                left, method = line.strip().rsplit(" -> ", 1)
                key = code(renamed + "#" + method)
                if key not in targets:
                    continue
                m = METHOD.fullmatch(left)
                if not m:
                    continue
                start, end, name, first, last = m.groups()
                for frame in matches:
                    tag, position = frame
                    if tag != key or (position and start and not int(start) <= position <= int(end)):
                        continue
                    source = name if "." in name else owner + "." + name
                    location = filename if "." not in name else None
                    number = None
                    if position and first and start:
                        number = int(first)
                        if last and int(last) > number:
                            number += min(position - int(start), int(last) - number)
                    elif position and not start:
                        number = position
                    result = f"{source} ({location or '?'}:{number or '?'}) [R8 {renamed}.{method}:{position}]"
                    if result not in matches[frame] and len(matches[frame]) < 12:
                        matches[frame].append(result)
    return matches


def resolve_debug(root, frames):
    files = list(root.rglob("*.kt"))
    return {(key, line): [f"{file}:{line or '?'}" for file in files if code(file.name) == key]
            for key, line in frames}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("diagnostic")
    parser.add_argument("--mapping", type=Path)
    parser.add_argument("--sources", type=Path, default=ROOT / "app/src/main/java")
    args = parser.parse_args()
    match = re.fullmatch(r"diag:([0-9]+\.[0-9]+\.[0-9]+[a-z]?)([drc])([0-9]+)\.([a-z]+)\.([a-z]+)"
                         r"\.([0-9]+)\.([0-9]+)(?:\.e[0-9]{2}\.[a-z]+\.[a-z]+\.[a-z]+\.[a-z]+)?"
                         r"(?:\.p[a-z]+\.[a-z0-9]{7})?((?:\.[0-9a-f]{8}x[0-9]{1,6}){1,5})(?::[0-9]+)?",
                         args.diagnostic)
    if not match:
        parser.error("Нужен код diag с позициями в программе.")
    version, mode, build, stage, cause, http, media, tail = match.groups()
    frames = [(part[:8], int(part[9:])) for part in tail[1:].split(".")]
    print(f"movieQ {version} #{build} | {stage} / {cause} | HTTP {http} | Media3 {media}")
    if mode != "d":
        if not args.mapping or not args.mapping.is_file():
            parser.error("Укажите --mapping с путём к mapping.txt именно от этой сборки.")
        results = resolve_release(args.mapping, frames)
    else:
        results = resolve_debug(args.sources, frames)
    for index, frame in enumerate(frames, 1):
        for result in results[frame] or ["Нет совпадения. Проверьте версию исходников или mapping.txt."]:
            print(f"{index}. {result}")


if __name__ == "__main__":
    main()
