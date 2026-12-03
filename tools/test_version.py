"""Regression tests for shared and legacy platform release versions."""
import os
import subprocess
import unittest
from unittest.mock import patch

from version import resolve_tag, versions


class VersionTest(unittest.TestCase):
    def test_platform_release_names(self):
        self.assertEqual(versions("android-v1.0", "android", True),
                         ("1.0", "1.0.0", 30101))
        self.assertEqual(versions("windows-v1.0", "windows", True),
                         ("1.0", "1.0.0", 30101))
        self.assertEqual(versions("android-v2.0", "android", True),
                         ("2.0", "2.0.0", 40101))
        self.assertEqual(versions("windows-v2.0.1", "windows", True),
                         ("2.0.1", "2.0.1", 40102))

    def test_shared_release_preserves_platform_version_numbers(self):
        for platform in ("android", "windows"):
            for suffix in ("1.0", "1.2.3", "255.99.99"):
                with self.subTest(platform=platform, suffix=suffix):
                    self.assertEqual(versions("release-v" + suffix, platform, True),
                                     versions(platform + "-v" + suffix, platform, True))

    def test_shared_tag_is_selected_for_both_previews(self):
        for platform in ("android", "windows"):
            with patch.dict(os.environ, {}, clear=True), patch(
                "version.subprocess.check_output", return_value="release-v1.2\n",
            ) as describe:
                self.assertEqual(resolve_tag(False, platform), "release-v1.2")
                describe.assert_called_once_with(
                    ["git", "describe", "--tags", "--abbrev=0", "--match",
                     "release-v[0-9]*", "--match", platform + "-v[0-9]*"],
                    text=True, stderr=subprocess.DEVNULL)

    def test_shared_release_validation(self):
        for tag in ("release-v1.02", "release-v1.2-preview", "release-v1.2.100"):
            with self.subTest(tag=tag), self.assertRaises(SystemExit):
                versions(tag, "android", True)
        with self.assertRaises(SystemExit):
            versions("release-v256.0", "windows", True)

    def test_wrong_platform_or_legacy_release_rejected(self):
        for tag in ("v2.0", "windows-v2.0", "android-v2.00",
                    "android-v2.0-preview", "android-v2.0.100"):
            with self.subTest(tag=tag), self.assertRaises(SystemExit):
                versions(tag, "android", True)

    def test_preview_supports_legacy_tags(self):
        self.assertEqual(versions("v2.0", "windows", False),
                         ("2.0", "2.0.0", 40101))

    def test_windows_major_limit(self):
        with self.assertRaises(SystemExit):
            versions("windows-v256.0", "windows", True)

    def test_explicit_release_tag_cannot_have_extra_whitespace(self):
        for value in (" android-v2.0", "android-v2.0 ", "android-v2.0\n"):
            with patch.dict(os.environ, {"RELEASE_VERSION": value}, clear=True):
                with self.assertRaises(SystemExit):
                    resolve_tag(True, "android")

    def test_preview_ignores_retired_unscoped_tags(self):
        with patch.dict(os.environ, {}, clear=True), patch(
            "version.subprocess.check_output",
            side_effect=subprocess.CalledProcessError(128, "git"),
        ) as describe:
            self.assertEqual(resolve_tag(False, "windows"), "v1.0")
            describe.assert_called_once_with(
                ["git", "describe", "--tags", "--abbrev=0", "--match",
                 "release-v[0-9]*", "--match", "windows-v[0-9]*"],
                text=True, stderr=subprocess.DEVNULL)

    def test_explicit_tag_is_used(self):
        with patch.dict(os.environ, {"RELEASE_VERSION": "android-v2.0"}, clear=True):
            self.assertEqual(resolve_tag(True, "android"), "android-v2.0")

    def test_first_preview_falls_back_but_release_requires_tag(self):
        with patch.dict(os.environ, {}, clear=True), patch(
            "version.subprocess.check_output",
            side_effect=subprocess.CalledProcessError(128, "git"),
        ):
            self.assertEqual(resolve_tag(False, "android"), "v1.0")
            with self.assertRaises(SystemExit):
                resolve_tag(True, "android")


if __name__ == "__main__":
    unittest.main()
