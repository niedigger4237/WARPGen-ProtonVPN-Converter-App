"""Verify the portable Windows artifact contains only the active DPI engine."""
from pathlib import Path
from zipfile import ZipFile

packages = list(Path("desktop/build/portable").glob("*.zip"))
assert packages, "No portable Windows package"
for path in packages:
    with ZipFile(path) as archive:
        names = set(archive.namelist())
        for required in ("WPToolkit/WPToolkit.exe", "WPToolkit/app/ciadpi.dll",
                         "WPToolkit/app/ciadpi-LICENSE.txt", "WPToolkit/runtime/bin/java.dll"):
            assert required in names and archive.getinfo(required).file_size > 0, required
        forbidden = {"ciadpi.exe", "warp_dpi_windows.dll"}
        assert not any(name.rsplit("/", 1)[-1].lower() in forbidden for name in names), "Retired engine found"
    print(f"Verified {path.name}: embedded DLL only")
