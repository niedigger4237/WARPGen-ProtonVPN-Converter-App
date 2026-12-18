#!/usr/bin/env python3
"""Validate Kotlin-generated synthetic exports using pinned native CLI parsers.

No Cloudflare registration, real account, tunnel startup or external traffic test.
Only the official release archives are downloaded, with pinned SHA-256.
"""
import gzip
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

MIHOMO = (
    "https://github.com/MetaCubeX/mihomo/releases/download/v1.19.35/mihomo-linux-amd64-v1-v1.19.35.gz",
    "9380a643f794c115f4ac25ee6a78267e88992290222dea2b3e3523ae5e622ccb",
)
XRAY = (
    "https://github.com/XTLS/Xray-core/releases/download/v26.11.9/Xray-linux-64.zip",
    "b651f7e1d9966ee2c1b1ee1bf8b52c72771824d3065dce96bbc8bcc19ed95f82",
)


def download(spec, target):
    url, expected = spec
    h = hashlib.sha256()
    total = 0
    with urllib.request.urlopen(url, timeout=60) as response, target.open("wb") as out:
        while chunk := response.read(1024 * 1024):
            total += len(chunk)
            if total > 128 * 1024 * 1024:
                raise RuntimeError("Release archive exceeds size limit")
            h.update(chunk)
            out.write(chunk)
    if h.hexdigest() != expected:
        raise RuntimeError("Release SHA-256 mismatch")


def run(args, work):
    # The fixtures are synthetic, but avoid logging complete configurations.
    result = subprocess.run([str(x) for x in args], cwd=work,
                            text=True, capture_output=True, timeout=60)
    if result.returncode:
        print(result.stdout[-4000:])
        print(result.stderr[-4000:], file=sys.stderr)
        raise RuntimeError(f"Native parser returned {result.returncode}")
    print(f"PASS: {Path(args[0]).name} {Path(args[-1]).name}", flush=True)


def main(fixtures, nf_core):
    expected = {f"warp-masque-{mode}-{core}.{ext}"
                for mode in ("h2", "h3")
                for core, ext in (("mihomo", "yaml"), ("xray", "json"))}
    expected.update(f"warp-masque-{mode}-nf-core.json" for mode in ("h2", "h3", "auto"))
    if {p.name for p in fixtures.iterdir() if p.is_file()} != expected:
        raise RuntimeError("Expected exactly seven Kotlin-generated MASQUE fixtures")
    if not nf_core.is_file():
        raise RuntimeError("Pinned NF Core parser is missing")
    with tempfile.TemporaryDirectory(prefix="masque-parser-") as tmp:
        work = Path(tmp)
        mh_archive = work / "mihomo.gz"
        xr_archive = work / "xray.zip"
        download(MIHOMO, mh_archive)
        download(XRAY, xr_archive)
        mh, xr = work / "mihomo", work / "xray"
        with gzip.open(mh_archive, "rb") as src, mh.open("wb") as out:
            import shutil
            shutil.copyfileobj(src, out)
        with zipfile.ZipFile(xr_archive) as archive, xr.open("wb") as out:
            with archive.open("xray") as src:
                shutil.copyfileobj(src, out)
        for binary in (mh, xr):
            binary.chmod(0o700)
        for mode in ("h2", "h3", "auto"):
            config = work / f"nf-core-{mode}.json"
            node = json.loads((fixtures / f"warp-masque-{mode}-nf-core.json").read_text(encoding="utf-8"))
            config.write_text(json.dumps({"log": {"disabled": True}, "outbounds": [node]}),
                              encoding="utf-8")
            run([nf_core, "check", "-c", config], work)
        for mode in ("h2", "h3"):
            mh_config = work / f"mihomo-{mode}.yaml"
            fragment = (fixtures / f"warp-masque-{mode}-mihomo.yaml").read_text(encoding="utf-8")
            mh_config.write_text(
                "mode: rule\nlog-level: error\n" + fragment
                + f"\nrules:\n  - MATCH,warp-masque-{mode}\n", encoding="utf-8")
            run([mh, "-t", "-d", work, "-f", mh_config], work)
            xr_config = work / f"xray-{mode}.json"
            node = json.loads((fixtures / f"warp-masque-{mode}-xray.json").read_text(encoding="utf-8"))
            xr_config.write_text(json.dumps({"log": {"loglevel": "error"}, "outbounds": [node]}),
                                 encoding="utf-8")
            run([xr, "run", "-test", "-config", xr_config], work)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: check_masque_exports.py FIXTURE_DIRECTORY NF_CORE_BINARY")
    main(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
