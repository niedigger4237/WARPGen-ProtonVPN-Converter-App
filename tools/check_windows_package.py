"""Verify the portable Windows artifact contains the active DLL and JVM only."""
from pathlib import Path
from zipfile import ZipFile

REQUIRED = (
    "WPToolkit/WPToolkit.exe",
    "WPToolkit/app/ciadpi.dll",
    "WPToolkit/app/ciadpi-LICENSE.txt",
    "WPToolkit/runtime/bin/java.dll",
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
        for name in names:
            parts = name.lower().split("/")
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


if __name__ == "__main__":
    main()
