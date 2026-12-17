"""Verify each experimental APK contains only the selected native ABI(s)."""
import hashlib
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}


def verify(directory, aar, destination):
    destination.mkdir(parents=True, exist_ok=True)
    seen = set()
    with ZipFile(aar) as source:
        expected = {abi: hashlib.sha256(source.read(f"jni/{abi}/libgojni.so")).digest()
                    for abi in ABIS}
    for apk in sorted(directory.glob("*.apk")):
        with ZipFile(apk) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)):
                raise ValueError("Duplicate APK entry")
            actual = {name.split("/")[1] for name in names
                      if name.startswith("lib/") and name.endswith(".so")}
            if actual == ABIS:
                label = "universal"
            elif len(actual) == 1 and actual <= ABIS:
                label = next(iter(actual))
            else:
                raise ValueError("Unexpected ABI set")
            if label in seen:
                raise ValueError("Duplicate APK variant")
            for abi in actual:
                data = archive.read(f"lib/{abi}/libgojni.so")
                if hashlib.sha256(data).digest() != expected[abi]:
                    raise ValueError("Wrong probe library")
                if not archive.read(f"lib/{abi}/libwarp_dpi.so"):
                    raise ValueError("Missing ByeDPI library")
            if not archive.read("assets/generator/licenses/nf-core-LICENSE.txt"):
                raise ValueError("Missing NF Core license")
        seen.add(label)
        shutil.copyfile(apk, destination / f"{label}.apk")
        print(f"Verified Lite APK {label}: {apk.stat().st_size} bytes")
    if seen != ABIS | {"universal"}:
        raise ValueError("Expected universal and three ABI APKs")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("Usage: check_lite_apks.py APK_DIRECTORY AAR OUTPUT_DIRECTORY")
    verify(*(Path(x) for x in sys.argv[1:]))
