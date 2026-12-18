import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile
from check_lite_apks import ABIS, verify


class ProbeAPKTest(unittest.TestCase):
    def test_exact_abi_and_library_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = root / "apks"
            apks.mkdir()
            aar = root / "probe.aar"
            with ZipFile(aar, "w") as z:
                for abi in ABIS:
                    z.writestr(f"jni/{abi}/libgojni.so", abi.encode())
            apk = apks / "app-release-unsigned.apk"

            def build(abis, wrong=False):
                with ZipFile(apk, "w") as z:
                    for abi in abis:
                        z.writestr(f"lib/{abi}/libgojni.so", b"wrong" if wrong else abi.encode())
                        z.writestr(f"lib/{abi}/libwarp_dpi.so", b"dpi")
                    z.writestr("assets/generator/licenses/nf-core-LICENSE.txt", b"license")

            build(ABIS)
            verify(apks, aar, root / "out")
            self.assertEqual(apk.read_bytes(), (root / "out" / "universal.apk").read_bytes())
            for abis in ({"arm64-v8a"}, ABIS - {"x86_64"}, ABIS | {"x86"}):
                build(abis)
                with self.assertRaisesRegex(ValueError, "Unexpected ABI set"):
                    verify(apks, aar, root / "out")
            build(ABIS, wrong=True)
            with self.assertRaisesRegex(ValueError, "Wrong probe library"):
                verify(apks, aar, root / "out")
            build(ABIS)
            extra = apks / "extra.apk"
            extra.write_bytes(apk.read_bytes())
            with self.assertRaisesRegex(ValueError, "Expected exactly one universal APK"):
                verify(apks, aar, root / "out")
            extra.unlink()
            apk.unlink()
            with self.assertRaisesRegex(ValueError, "Expected exactly one universal APK"):
                verify(apks, aar, root / "out")


if __name__ == "__main__":
    unittest.main()
