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
            verify(apks, aar, root / "out", "universal")
            for abi in ABIS:
                build({abi})
                verify(apks, aar, root / "out", abi)
            build(ABIS | {"x86"})
            with self.assertRaisesRegex(ValueError, "Unexpected ABI set"):
                verify(apks, aar, root / "out", "universal")
            build({"arm64-v8a"}, wrong=True)
            with self.assertRaisesRegex(ValueError, "Wrong probe library"):
                verify(apks, aar, root / "out", "arm64-v8a")
            build({"arm64-v8a"})
            with self.assertRaisesRegex(ValueError, "Expected"):
                verify(apks, aar, root / "out", "x86_64")


if __name__ == "__main__":
    unittest.main()
