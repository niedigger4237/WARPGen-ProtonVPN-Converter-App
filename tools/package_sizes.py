#!/usr/bin/env python3
"""Report compressed and extracted sizes without extracting package contents."""
from collections import defaultdict
from pathlib import Path
from zipfile import ZipFile
import sys


def category(name, apk):
    if apk:
        if name.startswith("lib/"):
            return "/".join(name.split("/")[:2])
        if name.startswith("assets/"):
            return "assets"
        if name.startswith("res/") or name == "resources.arsc":
            return "Android resources"
        if name.startswith("classes") and name.endswith(".dex"):
            return "DEX"
        return "other"
    if name.startswith("runtime/"):
        return "Java runtime"
    if name.startswith("app/"):
        return "application and dependencies"
    return "launcher and other"


def report(path):
    path = Path(path)
    groups = defaultdict(lambda: [0, 0])
    with ZipFile(path) as archive:
        for entry in archive.infolist():
            if entry.is_dir():
                continue
            counts = groups[category(entry.filename, path.suffix.lower() == ".apk")]
            counts[0] += entry.compress_size
            counts[1] += entry.file_size
    mib = 1024 * 1024
    print(f"{path.name}: archive {path.stat().st_size / mib:.2f} MiB")
    for name, (compressed, extracted) in sorted(groups.items()):
        print(f"  {name}: {compressed / mib:.2f} MiB compressed, {extracted / mib:.2f} MiB extracted")


if __name__ == "__main__":
    for filename in sys.argv[1:]:
        report(filename)
