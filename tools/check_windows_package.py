"""Verify the portable Windows artifact contains the active DLL and JVM only."""
from pathlib import Path
from zipfile import ZipFile

REQUIRED = (
    "WPToolkit.exe",
    "app/ciadpi.dll",
    "app/ciadpi-LICENSE.txt",
    "licenses/ByeDPIManager/LICENSE",
    "licenses/ByeDPIManager/NOTICE.txt",
    "runtime/bin/java.dll",
)
FORBIDDEN = {
    "ciadpi.exe", "warp_dpi_windows.dll", "electron.exe",
    "app.asar", "electron.asar", "default_app.asar",
}


def verify(path):
    with ZipFile(path) as archive:
        entries = archive.namelist()
        names = set(entries)
        if len(entries) != len(names):
            raise ValueError("Duplicate ZIP entries")
        for required in REQUIRED:
            if required not in names or archive.getinfo(required).file_size == 0:
                raise ValueError(f"Missing or empty package file: {required}")
        windows_paths = set()
        for name in names:
            parts = name.rstrip("/").split("/")
            if ("\\" in name or parts[0].casefold() == "wptoolkit" or
                    any(part in ("", ".", "..") or ":" in part or part.endswith((".", " ")) for part in parts)):
                raise ValueError(f"Unsafe Windows ZIP path: {name}")
            key = "/".join(part.casefold() for part in parts)
            if key in windows_paths:
                raise ValueError(f"Case-insensitive ZIP path collision: {name}")
            windows_paths.add(key)
            parts = key.split("/")
            if parts[-1] in FORBIDDEN or "node_modules" in parts or "app.asar.unpacked" in parts:
                raise ValueError(f"Retired engine or Electron content found: {name}")
        corrupt = archive.testzip()
        if corrupt is not None:
            raise ValueError(f"Corrupt ZIP entry: {corrupt}")


def main():
    packages = sorted(Path("desktop/build/portable").glob("*.zip"))
    if not packages:
        raise SystemExit("No portable Windows package")
    for path in packages:
        verify(path)
        print(f"Verified {path.name}: embedded DLL and JVM, no Electron")
        from package_sizes import report
        report(path)


if __name__ == "__main__":
    main()
