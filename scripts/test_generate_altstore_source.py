import tempfile
import unittest
from pathlib import Path

from generate_altstore_source import BUNDLE_ID, source


class GenerateAltStoreSourceTest(unittest.TestCase):
    def test_points_at_the_tagged_release_ipa(self):
        with tempfile.TemporaryDirectory() as directory:
            ipa = Path(directory) / "Metrolist.ipa"
            ipa.write_bytes(b"x" * 42)
            app = source("MetrolistGroup/Metrolist", "14.0.0", ipa, "2026-11-14")["apps"][0]
            self.assertEqual(BUNDLE_ID, app["bundleIdentifier"])
            self.assertEqual(
                {
                    "version": "14.0.0",
                    "date": "2026-11-14",
                    "downloadURL": "https://github.com/MetrolistGroup/Metrolist/releases/download/v14.0.0/Metrolist.ipa",
                    "size": 42,
                    "minOSVersion": "15.0",
                },
                app["versions"][0],
            )

    def test_fork_release_uses_tag_build_version_and_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            ipa = Path(directory) / "Metrolist-Anticensor-ios-14.2.1-10.ipa"
            ipa.write_bytes(b"x" * 7)
            result = source(
                "relaxxx89/Metrolist-Anticensor",
                "14.2.1",
                ipa,
                "2026-11-14",
                tag="v14.2.1-10",
                build_version="14.2.1.10",
                source_name="Metrolist Anticensor",
                identifier="com.relaxxx89.metrolist-anticensor.source",
                app_name="Metrolist Anticensor",
                developer_name="relaxxx89",
                description="A Material Design YouTube Music client with uncensored playback.",
                version_description="- Краткие изменения",
            )
            self.assertEqual("Metrolist Anticensor", result["name"])
            self.assertEqual("com.relaxxx89.metrolist-anticensor.source", result["identifier"])
            self.assertEqual("https://github.com/relaxxx89/Metrolist-Anticensor", result["website"])
            app = result["apps"][0]
            self.assertEqual(BUNDLE_ID, app["bundleIdentifier"])
            self.assertEqual("Metrolist Anticensor", app["name"])
            self.assertEqual("relaxxx89", app["developerName"])
            self.assertEqual(
                "https://raw.githubusercontent.com/relaxxx89/Metrolist-Anticensor/v14.2.1-10/fastlane/metadata/android/en-US/images/icon.png",
                app["iconURL"],
            )
            self.assertEqual(
                {
                    "version": "14.2.1",
                    "date": "2026-11-14",
                    "downloadURL": "https://github.com/relaxxx89/Metrolist-Anticensor/releases/download/v14.2.1-10/Metrolist-Anticensor-ios-14.2.1-10.ipa",
                    "size": 7,
                    "minOSVersion": "15.0",
                    "buildVersion": "14.2.1.10",
                    "localizedDescription": "- Краткие изменения",
                },
                app["versions"][0],
            )


if __name__ == "__main__":
    unittest.main()
