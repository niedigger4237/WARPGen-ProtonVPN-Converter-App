import unittest
from package_sizes import category


class PackageSizesTest(unittest.TestCase):
    def test_android_categories(self):
        self.assertEqual(category("classes2.dex", True), "DEX")
        self.assertEqual(category("lib/arm64-v8a/libwarp_dpi.so", True), "lib/arm64-v8a")
        self.assertEqual(category("assets/generator/warp_data.json", True), "assets")
        self.assertEqual(category("resources.arsc", True), "Android resources")

    def test_windows_categories(self):
        self.assertEqual(category("runtime/lib/modules", False), "Java runtime")
        self.assertEqual(category("app/ciadpi.dll", False), "application and dependencies")
        self.assertEqual(category("WPToolkit.exe", False), "launcher and other")


if __name__ == "__main__":
    unittest.main()
