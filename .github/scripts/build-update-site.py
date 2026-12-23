#!/usr/bin/env python3
"""Prepare only a previously verified, production-signed APK for public Pages.

No networking, credentials, signing, source copies or publication in this script.
"""
import argparse
import hashlib
import html
import json
from pathlib import Path
import re
import shutil
import subprocess

PACKAGE = "com.lizercool.radar"
MAX_APK_BYTES = 64 * 1024 * 1024
MAX_VERSION_CODE = 2_147_483_647
MANIFEST_FIELDS = {"versionCode", "versionName", "size", "sha256", "apk"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def run(*args):
    return subprocess.run(list(map(str, args)), check=True, capture_output=True,
                          text=True, encoding="utf-8").stdout


def file_digest(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def parse_badging(badging, tag):
    matches = re.findall(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'[^\r\n]*$", badging, re.M)
    require(len(matches) == 1, "Expected one APK package identity")
    package, code, name = matches[0]
    require(package == PACKAGE, "Wrong application ID")
    require("application-debuggable" not in badging, "Debuggable APK cannot be published")
    require("sdkVersion:'29'" in badging and "targetSdkVersion:'36'" in badging,
            "SDK compatibility changed; review publisher")
    require(tag == "android-v" + name, "Release tag does not match signed APK versionName")
    return int(code), name


def check_signer(report, expected_cert):
    require(bool(re.fullmatch(r"[a-f0-9]{64}", expected_cert)), "Invalid pinned certificate")
    require(bool(re.search(r"^Number of signers: 1$", report, re.M)), "Expected one signer")
    require(bool(re.search(r"^Verified using v(?:2|3) scheme.*: true$", report, re.M)),
            "Expected verified APK Signature Scheme v2/v3")
    match = re.findall(r"^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]{64})$", report, re.M)
    require(len(match) == 1 and match[0].lower() == expected_cert, "Certificate pin mismatch")


def validate_manifest(data):
    require(isinstance(data, dict) and set(data) == MANIFEST_FIELDS, "Invalid manifest fields")
    code, size, name, digest, apk = (data[k] for k in ("versionCode", "size", "versionName", "sha256", "apk"))
    require(type(code) is int and 1 <= code <= MAX_VERSION_CODE, "Invalid versionCode")
    require(type(size) is int and 1 <= size <= MAX_APK_BYTES, "Invalid APK size")
    require(isinstance(name, str) and len(name) <= 64 and bool(re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", name)),
            "Only stable three-part release names are accepted")
    require(isinstance(digest, str) and bool(re.fullmatch(r"[a-f0-9]{64}", digest)), "Invalid SHA-256")
    require(isinstance(apk, str) and apk == f"radar-{code}.apk", "Invalid relative APK filename")
    return data


def manifest_for(apk, code, name, expected_sha256):
    size = apk.stat().st_size
    require(1 <= size <= MAX_APK_BYTES, "APK exceeds supported size")
    digest = file_digest(apk)
    require(digest == expected_sha256, "Signed artifact SHA-256 changed")
    return validate_manifest({"versionCode": code, "versionName": name, "size": size,
                              "sha256": digest, "apk": f"radar-{code}.apk"})


def unique_pairs(items):
    values = {}
    for key, value in items:
        require(key not in values, "Duplicate JSON field")
        values[key] = value
    return values


def check_progress(manifest, previous, first_release):
    require(bool(previous) != first_release, "Choose existing feed or explicit first publication")
    if previous:
        require(previous.stat().st_size <= 8192, "Previous update metadata is too large")
        current = validate_manifest(json.loads(previous.read_text(encoding="utf-8"), object_pairs_hook=unique_pairs))
        require(manifest["versionCode"] > current["versionCode"], "Release versionCode must increase")


def stage(apk, data, output):
    require(not output.exists(), "Publication target must be a fresh directory")
    validate_manifest(data)
    dest = output / "updates"
    dest.mkdir(parents=True)
    copied = dest / data["apk"]
    shutil.copyfile(apk, copied)
    require(copied.stat().st_size == data["size"] and file_digest(copied) == data["sha256"], "Staged APK changed")
    (dest / "latest.json").write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
    (output / "index.html").write_text(
        '<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
        '<title>LizerCool Radar</title><main><h1>LizerCool Radar</h1><p>Подписанный APK для Android 10 и новее.</p>'
        f'<p><a href="updates/{data["apk"]}">Скачать версию {html.escape(data["versionName"])}</a></p>'
        '<p><a href="updates/latest.json">Метаданные обновления</a></p></main></html>\n', encoding="utf-8")
    actual = {str(p.relative_to(output)) for p in output.rglob("*") if p.is_file()}
    require(actual == {"index.html", "updates/latest.json", "updates/" + data["apk"]},
            "Unexpected files in Pages artifact")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--cert-sha256", required=True)
    parser.add_argument("--release-tag", required=True)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--previous", type=Path)
    group.add_argument("--first-release", action="store_true")
    args = parser.parse_args()
    require(args.apk.is_file() and not args.apk.is_symlink(), "Missing or unsafe signed artifact")
    apk_data = run(args.build_tools / "aapt", "dump", "badging", args.apk)
    code, name = parse_badging(apk_data, args.release_tag)
    check_signer(run(args.build_tools / "apksigner", "verify", "--verbose", "--print-certs", args.apk), args.cert_sha256)
    manifest = manifest_for(args.apk, code, name, args.sha256)
    check_progress(manifest, args.previous, args.first_release)
    stage(args.apk, manifest, args.output)
    print("Verified static publication directory:", args.output.name, json.dumps(manifest))


if __name__ == "__main__":
    main()
