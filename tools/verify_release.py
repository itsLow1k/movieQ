"""Inspect an actual APK, rather than assuming release settings reached the artifact."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import struct
import zipfile

ROOT = Path(__file__).resolve().parents[1]
# Public SHA-256 of the movieQ signing certificate, verified against 1.2.3a and 1.2.5.
RELEASE_CERTIFICATE = "c6c1e7b78ee314322d6e335d0eb233ac1dc47c82d55cb749ea6bca151688fe37"


def signing_fingerprint(output):
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", output, re.M)
    return signers[0].lower() if len(signers) == 1 else None


def properties(path):
    return dict(line.split("=", 1) for line in path.read_text(encoding="utf-8-sig").splitlines()
                if "=" in line and not line.lstrip().startswith("#"))


def sdk_path():
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        sdk = properties(ROOT / "local.properties").get("sdk.dir", "")
        sdk = sdk.replace("\\:", ":").replace("\\\\", "\\")
    path = Path(sdk)
    if not sdk or not (path / "build-tools").is_dir():
        raise SystemExit("Android SDK not found; set ANDROID_HOME")
    return path


def run(tool, *args):
    result = subprocess.run([str(tool), *map(str, args)], capture_output=True, encoding="utf-8", errors="replace")
    return result.returncode, result.stdout + result.stderr


def verify(apk, allow_unsigned=False, smoke=False, reference=None):
    versions = properties(ROOT / "version.properties")
    sdk = sdk_path()
    candidates = [p for p in (sdk / "build-tools").iterdir() if re.fullmatch(r"\d+(?:\.\d+)+", p.name)]
    tools = max(candidates, key=lambda p: tuple(map(int, p.name.split("."))))
    code, badging = run(tools / ("aapt.exe" if os.name == "nt" else "aapt"), "dump", "badging", apk)
    if code:
        raise SystemExit("Cannot read APK metadata: " + badging)
    expected_id = "ru.movieq.tv" + (".releasecheck" if smoke else "")
    expected_name = versions["versionName"] + ("-releasecheck" if smoke else "")
    checks = {
        "applicationId": f"name='{expected_id}'" in badging.splitlines()[0],
        "versionCode": f"versionCode='{versions['versionCode']}'" in badging.splitlines()[0],
        "versionName": f"versionName='{expected_name}'" in badging.splitlines()[0],
        "notDebuggable": "application-debuggable" not in badging,
        "tvLauncher": "leanback-launchable-activity: name='ru.movieq.tv.MainActivity'" in badging,
        "launcherActivity": "launchable-activity: name='ru.movieq.tv.MainActivity'" in badging,
        "minSdk23": "sdkVersion:'23'" in badging,
    }
    code, manifest = run(tools / ("aapt.exe" if os.name == "nt" else "aapt"), "dump", "xmltree", apk, "AndroidManifest.xml")
    if code:
        raise SystemExit("Cannot read merged manifest")
    checks["backupDisabled"] = bool(re.search(r"android:allowBackup\([^\n]*\)=\(type 0x12\)0x0", manifest))
    checks["notTestOnly"] = not bool(re.search(r"android:testOnly\([^\n]*\)=\(type 0x12\)0xffffffff", manifest))
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        dex = b"".join(archive.read(n) for n in names if re.fullmatch(r"classes\d*\.dex", n))
        checks["noDebugActivity"] = b"OfflineSearchDebugActivity" not in dex and "OfflineSearchDebugActivity" not in manifest
        checks["noPackagedSigningMaterial"] = not any(n.lower().endswith((".jks", ".keystore", "keystore.properties")) for n in names)
        signature_present = any(re.fullmatch(r"META-INF/[^/]+\.(?:RSA|DSA|EC)", n, re.I) for n in names)
        native_alignment = True
        for name in names:
            if not name.startswith(("lib/arm64-v8a/", "lib/x86_64/")) or not name.endswith(".so"):
                continue
            data = archive.read(name)
            if data[:6] != b"\x7fELF\x02\x01":
                native_alignment = False
                continue
            offset = struct.unpack_from("<Q", data, 32)[0]
            size, count = struct.unpack_from("<HH", data, 54)
            for index in range(count):
                entry = offset + index * size
                if struct.unpack_from("<I", data, entry)[0] == 1:
                    native_alignment &= struct.unpack_from("<Q", data, entry + 48)[0] >= 16384
        checks["native64Bit16KiBAlignment"] = native_alignment
    code, _ = run(tools / ("zipalign.exe" if os.name == "nt" else "zipalign"), "-c", "-P", "16", "4", apk)
    checks["zip16KiBAlignment"] = code == 0
    signature_present = signature_present or b"APK Sig Block 42" in apk.read_bytes()
    signer = tools / ("apksigner.bat" if os.name == "nt" else "apksigner")
    code, certificate = run(signer, "verify", "--print-certs", apk)
    signed = code == 0
    fingerprint = signing_fingerprint(certificate)
    checks["signedOrExplicitUnsignedCandidate"] = signed or (allow_unsigned and not signature_present)
    if signed and not smoke:
        checks["releaseSigningCertificate"] = fingerprint == RELEASE_CERTIFICATE
    if reference and signed and not smoke:
        old_code, old_certificate = run(signer, "verify", "--print-certs", reference)
        checks["sameSigningCertificate"] = old_code == 0 and fingerprint is not None and fingerprint == signing_fingerprint(old_certificate)
    result = {"apk": apk.name, "applicationId": expected_id, "versionName": expected_name,
              "versionCode": int(versions["versionCode"]), "signed": signed,
              "certificateSha256": fingerprint if signed else None,
              "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(), "checks": checks}
    failed = [name for name, passed in checks.items() if not passed]
    if failed:
        raise SystemExit("Release verification failed: " + ", ".join(failed))
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--allow-unsigned", action="store_true")
    parser.add_argument("--smoke", action="store_true")
    parser.add_argument("--reference-apk", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    result = verify(args.apk, args.allow_unsigned, args.smoke, args.reference_apk)
    output = json.dumps(result, indent=2, ensure_ascii=False)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(output + "\n", encoding="utf-8")
    print(output)
