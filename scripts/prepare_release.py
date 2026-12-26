"""Validate a signed APK and prepare the two small files published beside it."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess


def require(condition, reason):
    if not condition:
        raise SystemExit(reason)


def main():
    args = argparse.ArgumentParser()
    args.add_argument("tag")
    args.add_argument("apk", type=Path)
    args.add_argument("--cert", required=True, help="Expected SHA-256 fingerprint of the signing certificate")
    args.add_argument("--previous", type=Path, help="Path to the previous update.json, if published")
    options = args.parse_args()
    apk = options.apk.resolve()
    tag = options.tag
    require(re.fullmatch(r"v\d{1,6}\.\d{1,6}\.\d{1,6}", tag, re.ASCII), "Expected a vX.Y.Z tag")
    require(apk.name == "BatteryDiary.apk" and 0 < apk.stat().st_size <= 64 * 1024**2, "Invalid APK name or size")
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "35.0.0"
    signer = tools / ("apksigner.bat" if os.name == "nt" else "apksigner")
    verification = subprocess.check_output([signer, "verify", "--print-certs", apk], text=True, encoding="utf-8")
    certs = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", verification, re.M)
    expected = options.cert.strip().lower().replace(":", "")
    require(certs == [expected] and "CN=Android Debug" not in verification, "Unexpected signing certificate")
    aapt = tools / ("aapt.exe" if os.name == "nt" else "aapt")
    info = subprocess.check_output([aapt, "dump", "badging", apk], text=True, encoding="utf-8")
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", info, re.M)
    sdk = re.search(r"^sdkVersion:'(\d+)'", info, re.M)
    require(package and sdk and "application-debuggable" not in info, "Expected a release APK")
    identity, code, version = package.groups()
    require(identity == "com.bjut.batterydiary" and tag == "v" + version, "Package or tag mismatch")
    require(0 < int(code) <= 2_100_000_000 and int(sdk[1]) >= 26, "Invalid versionCode or minSdk")
    if options.previous and options.previous.is_file():
        previous = json.loads(options.previous.read_text(encoding="utf-8"))
        require(int(code) > previous["versionCode"], "Increase versionCode before releasing")
    notes = (Path("docs/releases") / (tag + ".md")).read_text(encoding="utf-8").strip()
    require(0 < len(notes.encode("utf-16-le")) <= 8000, "Expected 1 to 4000 UTF-16 units of release notes")
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    manifest = {
        "schema": 1, "packageName": identity, "versionCode": int(code), "versionName": version,
        "minSdk": int(sdk[1]), "apkSize": apk.stat().st_size, "sha256": digest, "notes": notes,
    }
    (apk.parent / "update.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    (apk.parent / "SHA256SUMS.txt").write_text(f"{digest}  {apk.name}\n", encoding="ascii")


if __name__ == "__main__":
    main()
