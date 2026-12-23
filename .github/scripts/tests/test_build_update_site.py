"""Offline tests of the exact public feed contract and fail-closed publication."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("publisher", Path(__file__).resolve().parents[1] / "build-update-site.py")
publisher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publisher)


class PublisherTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.apk = self.root / "test.apk"
        self.apk.write_bytes(b"synthetic unit-test bytes, not APK")
        self.digest = publisher.file_digest(self.apk)
        self.manifest = publisher.manifest_for(self.apk, 2, "0.1.1", self.digest)

    def test_stage_exact_public_allowlist(self):
        output = self.root / "site"
        publisher.stage(self.apk, self.manifest, output)
        self.assertEqual(json.loads((output / "updates/latest.json").read_text()), self.manifest)
        self.assertEqual((output / "updates/radar-2.apk").read_bytes(), self.apk.read_bytes())
        self.assertEqual({p.relative_to(output).as_posix() for p in output.rglob("*") if p.is_file()},
                         {"index.html", "updates/latest.json", "updates/radar-2.apk"})
        with self.assertRaises(ValueError):
            publisher.stage(self.apk, self.manifest, output)

    def test_invalid_and_ambiguous_manifest(self):
        for key, value in (("versionCode", True), ("versionCode", 0), ("size", 0),
                           ("size", publisher.MAX_APK_BYTES + 1), ("versionName", "0.1.1-beta"),
                           ("apk", "../radaR-2.apk"), ("apk", "https://other.example/radar-2.apk"),
                           ("sha256", "a" * 63), ("sha256", "A" * 64), ("extra", False)):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                publisher.validate_manifest({**self.manifest, key: value})
        with self.assertRaises(ValueError):
            json.loads('{"versionCode":2,"versionCode":3}', object_pairs_hook=publisher.unique_pairs)

    def test_digest_and_copy_mutation_rejected(self):
        with self.assertRaises(ValueError):
            publisher.manifest_for(self.apk, 2, "0.1.1", "0" * 64)
        self.apk.write_bytes(b"changed")
        with self.assertRaises(ValueError):
            publisher.stage(self.apk, self.manifest, self.root / "site")

    def test_previous_version_must_increase_or_explicit_first(self):
        old = self.root / "previous.json"
        old.write_text(json.dumps({**self.manifest, "versionCode": 1, "versionName": "0.1.0", "apk": "radar-1.apk"}))
        publisher.check_progress(self.manifest, old, False)
        publisher.check_progress(self.manifest, None, True)
        old.write_text(json.dumps(self.manifest))
        with self.assertRaises(ValueError):
            publisher.check_progress(self.manifest, old, False)
        with self.assertRaises(ValueError):
            publisher.check_progress(self.manifest, None, False)
        with self.assertRaises(ValueError):
            publisher.check_progress(self.manifest, old, True)

    def test_badging_and_signer_guards(self):
        badging = ("package: name='com.lizercool.radar' versionCode='2' versionName='0.1.1'\n"
                   "sdkVersion:'29'\ntargetSdkVersion:'36'\n")
        self.assertEqual(publisher.parse_badging(badging, "android-v0.1.1"), (2, "0.1.1"))
        for bad, tag in ((badging + "application-debuggable\n", "android-v0.1.1"),
                         (badging.replace("com.lizercool.radar", "example.app"), "android-v0.1.1"),
                         (badging, "android-v0.1.0")):
            with self.assertRaises(ValueError):
                publisher.parse_badging(bad, tag)
        cert = "c" * 64
        signature = (f"Number of signers: 1\nSigner #1 certificate SHA-256 digest: {cert}\n"
                     "Verified using v3 scheme (APK Signature Scheme v3): true\n")
        publisher.check_signer(signature, cert)
        for wrong in (signature.replace("signers: 1", "signers: 2"), signature.replace("true", "false")):
            with self.assertRaises(ValueError):
                publisher.check_signer(wrong, cert)
        with self.assertRaises(ValueError):
            publisher.check_signer(signature, "d" * 64)


if __name__ == "__main__":
    unittest.main()
