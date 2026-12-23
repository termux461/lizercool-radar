#!/usr/bin/env bash
# Check the actual built APK; never installs a package or contacts a server.
set -euo pipefail
export LC_ALL=C
here=$(cd "$(dirname "$0")/.." && pwd)
apk=${1:-"$here/app/build/outputs/apk/debug/app-debug.apk"}
srczip=${2:-}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
: "${sdk:?Set ANDROID_HOME to an installed Android SDK}"
bt=${RADAR_BUILD_TOOLS:-"$sdk/build-tools/35.0.0"}
for bin in "$bt/aapt" "$bt/apksigner"; do test -x "$bin" || { echo "Missing $bin" >&2; exit 2; }; done
test -f "$apk" || { echo "Missing APK: $apk" >&2; exit 2; }
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$bt/apksigner" verify --verbose --print-certs "$apk" > "$tmp/sig"
"$bt/aapt" dump badging "$apk" > "$tmp/badging"
python3 - "$apk" "$tmp/sig" "$tmp/badging" "$here" "$srczip" <<'PY'
import hashlib, os, re, stat, sys, zipfile
import xml.etree.ElementTree as ET
from pathlib import Path, PurePosixPath
apk, sigf, badgingf, here, srczip = sys.argv[1:]
sig, b = Path(sigf).read_text(), Path(badgingf).read_text()
def must(ok,msg):
    if not ok: raise SystemExit("FAIL: " + msg)
def digest(path):
    h=hashlib.sha256()
    with open(path,"rb") as f:
        for part in iter(lambda:f.read(1<<20), b""): h.update(part)
    return h.hexdigest()
must(re.search(r"^Number of signers: 1$",sig,re.M),"expected one signer")
must(re.search(r"^Verified using v(?:2|3) scheme\b.*: true$",sig,re.M),"expected verified APK Signature Scheme v2/v3")
cert=re.search(r"^Signer #1 certificate SHA-256 digest: (\w{64})$",sig,re.M)
must(cert,"signer certificate not found")
expected=os.getenv("RADAR_CERT_SHA256","").replace(":","").lower()
if expected: must(cert.group(1).lower()==expected,"signing certificate fingerprint mismatch")
# Tie checks to the release declared in this reviewed source revision, not
# forever to the initial 0.1.0 build.
gradle=(Path(here)/"app/build.gradle").read_text(encoding="utf-8")
codes=re.findall(r"^\s*versionCode\s+([0-9]+)\s*$",gradle,re.M)
names=re.findall(r"^\s*versionName\s+'([0-9]+\.[0-9]+\.[0-9]+)'\s*$",gradle,re.M)
must(len(codes)==len(names)==1,"cannot identify reviewed Gradle version")
must(re.search(r"^package: name='com\.lizercool\.radar' versionCode='"+re.escape(codes[0])+r"' versionName='"+re.escape(names[0])+r"'",b,re.M),"unexpected application/version")
must("sdkVersion:'29'" in b and "targetSdkVersion:'36'" in b,"unexpected SDK range")
must("launchable-activity: name='com.lizercool.radar.MainActivity'" in b,"launcher missing")
perms=set(re.findall(r"^uses-permission[^:]*: name='([^']+)'",b,re.M))
required={"android.permission.INTERNET","android.permission.ACCESS_NETWORK_STATE","android.permission.POST_NOTIFICATIONS","android.permission.REQUEST_INSTALL_PACKAGES"}
allowed=required|{"android.permission.WAKE_LOCK","android.permission.RECEIVE_BOOT_COMPLETED","android.permission.FOREGROUND_SERVICE","com.lizercool.radar.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
must(required<=perms and perms<=allowed, "unexpected or missing permissions: "+str(perms))
print("APK:",Path(apk).name,os.path.getsize(apk),"bytes; SHA-256",digest(apk))
print("Signer SHA-256:",cert.group(1),"(pin independently before public distribution)")
print("Debuggable:","application-debuggable" in b,"; min SDK 29; target SDK 36; only reviewed permissions present")
xmls=list((Path(here)/"app/build/test-results/testDebugUnitTest").glob("TEST-*.xml"))
if xmls:
    totals={k:sum(int(ET.parse(x).getroot().attrib.get(k,0)) for x in xmls) for k in ["tests","failures","errors","skipped"]}
    print("Existing local Gradle JVM reports (not device-test results):",totals)
    must(totals["tests"]>0 and totals["failures"]+totals["errors"]==0,"JVM test failures")
else: print("No local Gradle JVM reports. Rebuild testDebugUnitTest to verify test results.")
if srczip:
    seen=set(); files=set()
    with zipfile.ZipFile(srczip) as z:
        must(z.testzip() is None,"invalid CRC")
        for item in z.infolist():
            raw=item.filename
            p=PurePosixPath(raw); parts=p.parts
            must(raw not in seen and not p.is_absolute() and ".." not in parts and "\\" not in raw and ":" not in raw and not stat.S_ISLNK(item.external_attr >> 16),"unsafe ZIP member: "+raw)
            seen.add(raw)
            lowparts=[c.lower() for c in parts]
            deny={".gradle",".git",".idea","build","out",".cxx","node_modules","toolchain","captures","private","secrets","android-home"}
            must(not (set(lowparts) & deny),"cache or private directory: "+raw)
            if item.is_dir(): continue
            leaf=lowparts[-1]
            must(leaf not in {"local.properties","key.properties",".env","debug.keystore","id_rsa","id_ed25519"} and not leaf.startswith(".env.") and not leaf.endswith((".jks",".keystore",".p12",".pfx",".pk8",".pkcs12",".jwk",".apk",".aab",".class",".dex",".log",".hprof","~")),"local/secret/build artifact: "+raw)
            if leaf.endswith(".jar"): must(parts[-3:]==("gradle","wrapper","gradle-wrapper.jar"),"unexpected binary JAR: "+raw)
            data=z.read(item)
            must(not re.search(rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----",data),"private key material: "+raw)
            files.add(raw)
        for f in ["gradlew","gradlew.bat","gradle/wrapper/gradle-wrapper.jar","README.md","BUILD.md","app/build.gradle","app/src/main/AndroidManifest.xml","app/src/main/java/com/lizercool/radar/MainActivity.java"]:
            must(any(p==f or p.endswith("/"+f) for p in files),"source missing: "+f)
    print("Source ZIP:",len(files),"files; SHA-256",digest(srczip),"; excludes reviewed cache and secret patterns")
PY
