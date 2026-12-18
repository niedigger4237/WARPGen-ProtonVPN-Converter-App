"""Source contracts for the Android IME viewport; actual keyboard tests need a device."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android/app/src/main"
UI = ROOT / "shared/ui/src/main/kotlin/com/niefigger/wptoolkit/generator"
A = "{http://schemas.android.com/apk/res/android}"


class EditorImeContract(unittest.TestCase):
    def test_activity_explicitly_resizes(self):
        node = ET.parse(ANDROID / "AndroidManifest.xml").getroot().find("./application/activity")
        self.assertEqual(".ConverterActivity", node.get(A + "name"))
        self.assertEqual("adjustResize", node.get(A + "windowSoftInputMode"))

    def test_insets_and_footer_share_keyboard_state(self):
        code = (ANDROID / "java/com/niefigger/wptoolkit/ConverterActivity.kt").read_text()
        self.assertIn("enableEdgeToEdge()", code)
        self.assertIn("fillMaxSize().systemBarsPadding().imePadding()", code)
        self.assertIn("WindowInsets.ime.getBottom(LocalDensity.current) > 0", code)
        self.assertIn("if (!keyboardVisible && warpState.canShowEditActions)", code)
        self.assertIn("if (!keyboardVisible && proton.isEditing)", code)

    def test_long_fields_and_paste_dialog_remain_scrollable(self):
        common = (UI / "common/GeneratorComponents.kt").read_text()
        self.assertIn("maxLines = if (singleLine) 1 else 6", common)
        proton = (UI / "proton/ProtonScreen.kt").read_text()
        dialog = proton.split("private fun ProtonTextDialog", 1)[1].split("private fun redactChainKeys", 1)[0]
        self.assertIn("verticalScroll(rememberScrollState())", dialog)
        self.assertIn("minLines = 1, maxLines = if (multiline) 6 else 1", dialog)


if __name__ == "__main__":
    unittest.main()
