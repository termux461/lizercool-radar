import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("radar_release", Path(__file__).resolve().parents[1] / "verify-release-request.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)

class Requests(unittest.TestCase):
    def setUp(self):
        self.req = dict(source="1"*40, distribution="2"*40, versionCode=3, versionName="0.1.2", sha256="a"*64)
        self.gradle = "    versionCode 3\n    versionName '0.1.2'\n"
    def check(self, req, **kwargs):
        return release.validate_request(req, self.req["source"], self.gradle, **kwargs)
    def test_valid_request(self):
        self.assertEqual(self.check(self.req)["file"], "radar-3.apk")
    def test_reject_mismatch(self):
        for item in ({"versionCode":True},{"versionCode":2},{"source":"a"*40},{"distribution":"main"},
                     {"versionName":"0.1.2\nvalue=bad"},{"sha256":"x"*64},{"extra":"field"}):
            with self.subTest(item=item), self.assertRaises(ValueError):
                self.check(dict(self.req, **item))
    def test_monotonic(self):
        for old in ({"versionCode":3},{"versionCode":4}):
            with self.assertRaises(ValueError):
                self.check(self.req, previous=old)
    def test_duplicate_and_overlong_json(self):
        with tempfile.TemporaryDirectory() as root:
            p=Path(root)/"r"
            for v in ('{"source":"one","source":"two"}'," "*8200):
                p.write_text(v)
                with self.assertRaises(ValueError): release.load_json(p)
    def test_rejects_mismatched_metadata_before_tools(self):
        m=dict(versionCode=3,versionName="0.1.2",sha256="b"*64,size=12,apk="radar-3.apk")
        with self.assertRaises(ValueError):
            release.verify_payload(self.req,m,Path("radar-3.apk"),Path("tools"))
