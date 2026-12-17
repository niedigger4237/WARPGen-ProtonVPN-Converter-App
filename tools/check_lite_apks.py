"""Verify each APK contains exactly the selected native ABI(s) and probe bytes."""
import hashlib
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}


def verify(directory, aar, destination, variant=None):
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
                raise ValueError(f"Unexpected ABI set in {apk.name}: {sorted(actual)}")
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
    required = {variant} if variant else ABIS | {"universal"}
    if seen != required:
        raise ValueError(f"Expected {sorted(required)}, got {sorted(seen)}")


if __name__ == "__main__":
    if len(sys.argv) not in (4, 5):
        raise SystemExit("Usage: check_lite_apks.py APK_DIRECTORY AAR OUTPUT_DIRECTORY [ABI]")
    variant = sys.argv[4] if len(sys.argv) == 5 else None
    if variant and variant not in ABIS | {"universal"}:
        raise SystemExit("Invalid ABI")
    verify(*(Path(x) for x in sys.argv[1:4]), variant=variant)
