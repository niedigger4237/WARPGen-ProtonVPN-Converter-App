"""Check package and signing certificate continuity without reading signing secrets."""
import re
import subprocess
import sys
from pathlib import Path


def signer_digest(text):
    # Build Tools 37 can prefix a signer with the signature scheme. Several
    # schemes can refer to one certificate. A public key digest is not a cert.
    certificates = set()
    for line in text.splitlines():
        if "Signer" not in line or "certificate SHA-256 digest:" not in line:
            continue
        match = re.search(r"\bcertificate SHA-256 digest:\s*([0-9a-fA-F]{64})\s*$", line)
        if not match:
            raise ValueError("Malformed signing certificate digest")
        certificates.add(match.group(1).lower())
    if len(certificates) != 1:
        raise ValueError("Expected one distinct signing certificate across all schemes")
    return certificates.pop()


def identity(tools, apk):
    def run(name, *args):
        return subprocess.check_output([tools / name, *args, apk], text=True)

    cert = signer_digest(run("apksigner", "verify", "--verbose", "--print-certs"))
    print(f"::notice title=Android identity::{apk.name} certificate SHA256 {cert}", flush=True)
    info = run("aapt2", "dump", "badging")
    match = re.search(r"^package: name='com[.]niefigger[.]wptoolkit' versionCode='(\d+)'", info, re.M)
    if not match:
        raise ValueError("Unexpected application ID or version metadata")
    print(f"::notice title=Android identity::{apk.name} com.niefigger.wptoolkit versionCode={match[1]}", flush=True)
    return cert, int(match[1])


def main(tools, reference, preview):
    previous, before = identity(tools, reference)
    current, after = identity(tools, preview)
    if current != previous or after < before:
        raise ValueError("Preview signer or versionCode is incompatible with reference APK")


if __name__ == "__main__":
    try:
        main(*map(Path, sys.argv[1:]))
    except Exception as error:
        print(f"::error::{error}")
        sys.exit(1)
