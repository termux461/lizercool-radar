#!/usr/bin/env python3
"""Validate an offline-signed Android release request. Never handles a private key."""
import argparse
import importlib.util
import json
import re
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("radar_stage", HERE / "build-update-site.py")
stage = importlib.util.module_from_spec(spec)
spec.loader.exec_module(stage)
PIN = "4a9a46dd48983a96c50acfe0572dcf2dcffeeeb4f6224ff93242cf38c6ca2068"
FIELDS = {"source", "distribution", "versionCode", "versionName", "sha256"}


def load_json(path):
    stage.require(path.is_file() and not path.is_symlink() and path.stat().st_size <= 8192, "Invalid metadata file")
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=stage.unique_pairs)


def validate_request(req, source, gradle, previous=None):
    stage.require(type(req) is dict and set(req) == FIELDS, "Bad release request fields")
    for field in ("source", "distribution"):
        stage.require(type(req[field]) is str and re.fullmatch("[0-9a-f]{40}", req[field]), "Invalid commit SHA")
    stage.require(req["source"] == source, "Request must immediately follow its source commit")
    code, name, sha = req["versionCode"], req["versionName"], req["sha256"]
    stage.validate_manifest(dict(versionCode=code, versionName=name, size=1, sha256=sha, apk=f"radar-{code}.apk"))
    codes = re.findall(r"^\s*versionCode\s+([0-9]+)\s*$", gradle, re.M)
    names = re.findall(r"^\s*versionName\s+'([^']+)'\s*$", gradle, re.M)
    stage.require(codes == [str(code)] and names == [name], "Version disagrees with source Gradle configuration")
    if previous is not None:
        stage.require(type(previous) is dict and type(previous.get("versionCode")) is int
                      and previous["versionCode"] < code, "Release version code must increase")
    return {"dist": req["distribution"], "tag": "android-v" + name, "file": f"radar-{code}.apk",
            "source": source, "apk_sha256": sha}


def verify_payload(req, metadata, apk, tools):
    manifest = stage.validate_manifest(metadata)
    for k in ("versionCode", "versionName", "sha256"):
        stage.require(manifest[k] == req[k], "Metadata disagrees with release request")
    stage.require(apk.name == manifest["apk"] and apk.is_file() and not apk.is_symlink(), "Invalid APK path")
    stage.require(apk.stat().st_size == manifest["size"] and stage.file_digest(apk) == manifest["sha256"], "Invalid APK bytes")
    stage.check_signer(stage.run(tools / "apksigner", "verify", "--verbose", "--print-certs", apk), PIN)
    actual = stage.parse_badging(stage.run(tools / "aapt", "dump", "badging", apk), "android-v" + manifest["versionName"])
    stage.require(actual == (manifest["versionCode"], manifest["versionName"]), "Invalid APK version")
    return manifest


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("command", choices=("request", "payload"))
    p.add_argument("--request", type=Path, required=True)
    p.add_argument("--source")
    p.add_argument("--gradle", type=Path)
    p.add_argument("--previous", type=Path)
    p.add_argument("--metadata", type=Path)
    p.add_argument("--apk", type=Path)
    p.add_argument("--tools", type=Path)
    a = p.parse_args()
    req = load_json(a.request)
    if a.command == "request":
        assert a.source and a.gradle
        fields = validate_request(req, a.source, a.gradle.read_text(), load_json(a.previous) if a.previous else None)
        for k, v in fields.items():
            print(f"{k}={v}")
    else:
        assert a.metadata and a.apk and a.tools
        verify_payload(req, load_json(a.metadata), a.apk, a.tools)
        print("Signed release APK verified.")


if __name__ == "__main__":
    main()
