"""Verify exactly one universal APK, all three ABIs and probe byte identity."""
import hashlib
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}


def verify(directory, aar, destination):
    apks = sorted(directory.glob("*.apk"))
    if len(apks) != 1:
        raise ValueError(f"Expected exactly one universal APK, got {len(apks)}")
    apk = apks[0]
    with ZipFile(aar) as source:
        expected = {abi: hashlib.sha256(source.read(f"jni/{abi}/libgojni.so")).digest()
                    for abi in ABIS}
    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate APK entry")
        actual = {name.split("/")[1] for name in names
                  if name.startswith("lib/") and name.endswith(".so")}
        if actual != ABIS:
            raise ValueError(f"Unexpected ABI set in {apk.name}: {sorted(actual)}")
        for abi in ABIS:
            data = archive.read(f"lib/{abi}/libgojni.so")
            if not data or hashlib.sha256(data).digest() != expected[abi]:
                raise ValueError("Wrong probe library")
            if not archive.read(f"lib/{abi}/libwarp_dpi.so"):
                raise ValueError("Missing ByeDPI library")
        if not archive.read("assets/generator/licenses/nf-core-LICENSE.txt"):
            raise ValueError("Missing NF Core license")
    destination.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(apk, destination / "universal.apk")
    print(f"Verified universal APK: {apk.stat().st_size} bytes")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("Usage: check_lite_apks.py APK_DIRECTORY AAR OUTPUT_DIRECTORY")
    verify(*(Path(x) for x in sys.argv[1:]))
