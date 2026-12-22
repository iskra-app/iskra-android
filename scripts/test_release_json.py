"""Проверки правил публикации без ключа и сети."""

from contextlib import redirect_stderr, redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import release_json as release

DIGEST = "ab" * 32
SIGNER = (
    "Verified using v3 scheme (APK Signature Scheme v3): true\n"
    "Number of signers: 1\n"
    f"Signer #1 certificate SHA-256 digest: {DIGEST}\n"
)
BADGING = (
    "package: name='wtf.iskra' versionCode='1' versionName='0.3.0'\n"
    "minSdkVersion:'29'\n"
    "native-code: 'arm64-v8a'\n"
)


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.dist = Path(temporary.name)
        self.notes = self.dist / "notes.json"
        self.notes.write_text(json.dumps({lang: "OK" for lang in release.LANGUAGES}))
        self.apk = self.dist / "iskra-0.3.0-gms-arm64-v8a.apk"
        for key in ("gms-arm64-v8a", "gms-x86_64", "foss-arm64-v8a", "foss-x86_64"):
            (self.dist / f"iskra-0.3.0-{key}.apk").write_bytes(key.encode())
        self.manifest = self.dist / "release.json"
        self.enterContext(redirect_stderr(io.StringIO()))
        self.enterContext(redirect_stdout(io.StringIO()))

    def test_strict_pin(self):
        self.assertEqual(release.fingerprint("AB:" * 31 + "AB"), DIGEST)
        self.assertEqual(release.fingerprint(DIGEST), DIGEST)
        for value in ("", DIGEST + "\n", ":" + DIGEST, DIGEST[:-1], DIGEST + "00", "xy" * 32):
            with self.subTest(value=value), self.assertRaises(SystemExit):
                release.fingerprint(value)

    @patch("release_json.subprocess.run")
    def test_single_verified_signer(self, run):
        run.return_value.returncode = 0
        for label in ("Signer #1", "V3.0 Signer:"):
            run.return_value.stdout = SIGNER.replace("Signer #1", label)
            self.assertEqual(release.certificate("apksigner", self.apk), DIGEST)
        for text in (
            SIGNER.replace("true", "false"),
            SIGNER.replace("Signer #1", "V2 Signer:"),
            SIGNER.replace("signers: 1", "signers: 2"),
            SIGNER + f"Signer #2 certificate SHA-256 digest: {DIGEST}\n",
            SIGNER[:-5],
        ):
            run.return_value.stdout = text
            with self.subTest(text=text), self.assertRaises(SystemExit):
                release.certificate("apksigner", self.apk)
        run.return_value.stdout = SIGNER
        run.return_value.returncode = 1
        with self.assertRaises(SystemExit):
            release.certificate("apksigner", self.apk)

    @patch("release_json.subprocess.run")
    def test_abi_and_debug(self, run):
        run.return_value.returncode = 0
        run.return_value.stdout = BADGING
        self.assertEqual(release.badging("aapt2", self.apk, "arm64-v8a"), ("wtf.iskra", 1, "0.3.0", 29))
        with self.assertRaises(SystemExit):
            release.badging("aapt2", self.apk, "x86_64")
        run.return_value.stdout += "application-debuggable\n"
        with self.assertRaises(SystemExit):
            release.badging("aapt2", self.apk, "arm64-v8a")

    def generate(self, expected=DIGEST):
        args = ["release_json.py", "--dist", str(self.dist), "--notes", str(self.notes),
                "--apksigner", "apksigner", "--aapt2", "aapt2", "--expect-cert", expected]
        with patch("sys.argv", args):
            release.main()

    @patch("release_json.certificate", return_value=DIGEST)
    @patch("release_json.badging", return_value=("wtf.iskra", 1, "0.3.0", 29))
    def test_complete_release_only(self, badging, certificate):
        with self.assertRaises(SystemExit):
            self.generate("de" * 32)
        self.assertFalse(self.manifest.exists())
        certificate.side_effect = [DIGEST, DIGEST, "de" * 32, DIGEST]
        with self.assertRaises(SystemExit):
            self.generate()
        certificate.side_effect = None
        self.assertFalse(self.manifest.exists())
        self.apk.with_name("iskra-0.3.0-foss-x86_64.apk").unlink()
        with self.assertRaises(SystemExit):
            self.generate()
        self.assertFalse(self.manifest.exists())

    @patch("release_json.certificate", return_value=DIGEST)
    @patch("release_json.badging", return_value=("wtf.iskra", 1, "0.3.0", 29))
    def test_hashes_come_from_files(self, badging, certificate):
        self.generate()
        doc = json.loads(self.manifest.read_text())
        self.assertEqual(doc["signingCertSha256"], DIGEST)
        self.assertEqual(len(doc["assets"]), 4)
        for key, asset in doc["assets"].items():
            self.assertEqual(asset["sha256"], hashlib.sha256(key.encode()).hexdigest())


if __name__ == "__main__":
    unittest.main()
