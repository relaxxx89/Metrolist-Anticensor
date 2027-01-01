#!/usr/bin/env python3
"""Write an AltStore/SideStore source for a stable release IPA.

Upstream publishes it as `metrolist-altstore.json`, so its stable source URL is
https://github.com/MetrolistGroup/Metrolist/releases/latest/download/metrolist-altstore.json.
"""

import argparse
import datetime
import json
from pathlib import Path

BUNDLE_ID = "com.metrolist.MetrolistApp"
MIN_OS_VERSION = "15.0"


def source(
    repository: str,
    version: str,
    ipa: Path,
    date: str,
    *,
    tag: str | None = None,
    build_version: str | None = None,
    source_name: str = "Metrolist",
    identifier: str = "com.metrolist.source",
    app_name: str = "Metrolist",
    developer_name: str = "MetrolistGroup",
    description: str = "A Material Design YouTube Music client.",
    version_description: str | None = None,
) -> dict:
    release_tag = tag or f"v{version}"
    raw = f"https://raw.githubusercontent.com/{repository}/{release_tag}"
    version_entry = {
        "version": version,
        "date": date,
        "downloadURL": f"https://github.com/{repository}/releases/download/{release_tag}/{ipa.name}",
        "size": ipa.stat().st_size,
        "minOSVersion": MIN_OS_VERSION,
    }
    if build_version:
        version_entry["buildVersion"] = build_version
    if version_description:
        version_entry["localizedDescription"] = version_description
    return {
        "name": source_name,
        "identifier": identifier,
        "website": f"https://github.com/{repository}",
        "apps": [
            {
                "name": app_name,
                "bundleIdentifier": BUNDLE_ID,
                "developerName": developer_name,
                "localizedDescription": description,
                "iconURL": f"{raw}/fastlane/metadata/android/en-US/images/icon.png",
                "versions": [version_entry],
            }
        ],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository")
    parser.add_argument("version")
    parser.add_argument("ipa", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--tag", help="release tag used in URLs (default: v<version>)")
    parser.add_argument("--build-version", help="CFBundleVersion to publish as buildVersion")
    parser.add_argument("--source-name", default="Metrolist")
    parser.add_argument("--identifier", default="com.metrolist.source")
    parser.add_argument("--app-name", default="Metrolist")
    parser.add_argument("--developer-name", default="MetrolistGroup")
    parser.add_argument("--description", default="A Material Design YouTube Music client.")
    parser.add_argument("--version-description-file", type=Path, help="release changes shown for this version")
    args = parser.parse_args()
    version_description = None
    if args.version_description_file:
        version_description = args.version_description_file.read_text(encoding="utf-8").strip()
        if not version_description:
            parser.error("version description file is empty")
    date = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
    args.output.write_text(
        json.dumps(
            source(
                args.repository,
                args.version,
                args.ipa,
                date,
                tag=args.tag,
                build_version=args.build_version,
                source_name=args.source_name,
                identifier=args.identifier,
                app_name=args.app_name,
                developer_name=args.developer_name,
                description=args.description,
                version_description=version_description,
            ),
            indent=2,
        )
        + "\n"
    )
