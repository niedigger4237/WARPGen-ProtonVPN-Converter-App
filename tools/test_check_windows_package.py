"""Regression tests for the portable Windows package verifier."""
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile
import warnings

from check_windows_package import REQUIRED, verify


class PackageVerificationTest(unittest.TestCase):
    def check(self, entries, invalid=False):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "package.zip"
            with warnings.catch_warnings():
                warnings.simplefilter("ignore", UserWarning)
                with ZipFile(path, "w") as archive:
                    for name, data in entries:
                        archive.writestr(name, data)
            if invalid:
                with self.assertRaises(ValueError):
                    verify(path)
            else:
                verify(path)

    def test_valid_package(self):
        self.check([(name, b"data") for name in REQUIRED])

    def test_missing_or_empty_required_file(self):
        for name in REQUIRED:
            with self.subTest(name=name):
                self.check([(item, b"data") for item in REQUIRED if item != name], True)
                self.check([(item, b"" if item == name else b"data") for item in REQUIRED], True)

    def test_retired_content(self):
        for name in ("ciadpi.exe", "warp_dpi_windows.dll", "Electron.exe", "app.asar",
                     "node_modules/package/index.js", "app.asar.unpacked/index.js"):
            with self.subTest(name=name):
                self.check([(item, b"data") for item in REQUIRED] + [("app/" + name, b"data")], True)

    def test_duplicate_entry(self):
        self.check([(name, b"data") for name in REQUIRED] + [(REQUIRED[0], b"duplicate")], True)

    def test_unsafe_windows_paths(self):
        for name in ("../outside", "app/../outside", "app/./x",
                     "app/a\\\\b", "app/file:stream", "app/file.",
                     "app/file ", "/app/x"):
            with self.subTest(name=name):
                self.check([(item, b"data") for item in REQUIRED] + [(name, b"data")], True)

    def test_nested_application_folder(self):
        self.check([("WPToolkit/" + name, b"data") for name in REQUIRED], True)
        self.check([(name, b"data") for name in REQUIRED] + [("WPToolkit/extra", b"data")], True)

    def test_case_insensitive_collision(self):
        self.check([(name, b"data") for name in REQUIRED] + [(REQUIRED[0].upper(), b"duplicate")], True)


if __name__ == "__main__":
    unittest.main()
