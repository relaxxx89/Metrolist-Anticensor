#!/usr/bin/env python3
"""Build Anticensor fork release notes from curated notes or first-parent changes."""

import argparse
import html
import re
import subprocess
from pathlib import Path

INSTALLATION_MARKER = "<!-- metrolist-installation -->"
MAX_FALLBACK_CHANGES = 20
VERSION_PATTERN = re.compile(r"^\d+\.\d+\.\d+$")
BUILD_PATTERN = re.compile(r"^[1-9]\d*$")
REPOSITORY_PATTERN = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
UPSTREAM_TAG_PATTERN = re.compile(r"^v\d+\.\d+\.\d+$")
REF_PATTERN = re.compile(r"^v\d+\.\d+\.\d+(?:-[A-Za-z0-9._-]+)?$")
COMMIT_PATTERN = re.compile(r"^[0-9a-f]{40}$")


def git(root: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-C", str(root), *args], text=True)


def validate_arguments(
    repository: str,
    upstream_repository: str,
    upstream_tag: str,
    version: str,
    build: str,
    previous_tag: str,
) -> None:
    if not REPOSITORY_PATTERN.fullmatch(repository):
        raise ValueError(f"Invalid repository: {repository}")
    if not REPOSITORY_PATTERN.fullmatch(upstream_repository):
        raise ValueError(f"Invalid upstream repository: {upstream_repository}")
    if not UPSTREAM_TAG_PATTERN.fullmatch(upstream_tag):
        raise ValueError(f"Invalid upstream tag: {upstream_tag}")
    if not VERSION_PATTERN.fullmatch(version):
        raise ValueError(f"Invalid fork base version: {version}")
    if not BUILD_PATTERN.fullmatch(build):
        raise ValueError(f"Invalid fork build number: {build}")
    if previous_tag and not REF_PATTERN.fullmatch(previous_tag):
        raise ValueError(f"Invalid previous release tag: {previous_tag}")


def curated_notes(root: Path, tag: str) -> str | None:
    path = root / "scripts" / "fork-release-notes" / f"{tag}.md"
    if not path.is_file():
        return None
    text = path.read_text(encoding="utf-8").replace("\r\n", "\n").replace("\r", "\n").strip()
    if not text:
        raise ValueError(f"Curated fork release notes are empty: {path}")
    if "<!--" in text:
        raise ValueError(f"Curated fork release notes must not contain HTML comments: {path}")
    return text


def resolve_commit(root: Path, ref: str) -> str | None:
    result = subprocess.run(
        ["git", "-C", str(root), "rev-parse", "--verify", f"{ref}^{{commit}}"],
        capture_output=True,
        text=True,
    )
    return result.stdout.strip() if result.returncode == 0 else None


def is_ancestor(root: Path, ancestor: str, descendant: str) -> bool:
    return subprocess.run(
        ["git", "-C", str(root), "merge-base", "--is-ancestor", ancestor, descendant],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    ).returncode == 0


def sanitize_subject(subject: str) -> str:
    subject = re.sub(r"[\x00-\x1f\x7f]+", " ", subject)
    subject = html.escape(" ".join(subject.split()), quote=False)
    subject = subject.replace("`", "'").replace("[", r"\[").replace("]", r"\]")
    if len(subject) > 200:
        subject = subject[:199].rstrip() + "…"
    return subject


def fallback_changes(root: Path, previous_tag: str) -> str:
    head = git(root, "rev-parse", "HEAD").strip()
    if not COMMIT_PATTERN.fullmatch(head):
        raise ValueError(f"Unexpected build commit: {head}")
    base = resolve_commit(root, previous_tag) if previous_tag else None
    if base is None or not is_ancestor(root, base, head):
        raise ValueError("No usable previous fork release tag was found for release notes fallback")

    output = git(root, "log", "--first-parent", "--format=%x1e%P%x1f%s%x1f%b", f"{base}..{head}")
    subjects = []
    seen = set()
    for record in output.split("\x1e"):
        if not record.strip():
            continue
        parents, subject, body = (record.split("\x1f", 2) + ["", ""])[:3]
        title = subject
        if len(parents.split()) > 1:
            body_title = next((line.strip() for line in body.splitlines() if line.strip()), "")
            if body_title and not body_title.startswith("Merge "):
                title = body_title
        title = sanitize_subject(title)
        if not title or title in seen:
            continue
        seen.add(title)
        subjects.append(title)
    if not subjects:
        return "No fork changes since the previous fork release."
    extra = len(subjects) - MAX_FALLBACK_CHANGES
    lines = [f"- {title}" for title in subjects[:MAX_FALLBACK_CHANGES]]
    if extra > 0:
        lines.append(f"- … and {extra} more changes in the commit history")
    return "\n".join(lines)


def generate_changes(root: Path, tag: str, previous_tag: str) -> str:
    curated = curated_notes(root, tag)
    if curated is not None:
        return curated
    return fallback_changes(root, previous_tag)


def render_release_notes(
    changes: str,
    *,
    repository: str,
    upstream_repository: str,
    upstream_tag: str,
    version: str,
    build: str,
    commit: str,
) -> str:
    if "<!--" in changes:
        raise ValueError("Fork changes must not contain HTML comments")
    if not COMMIT_PATTERN.fullmatch(commit):
        raise ValueError(f"Unexpected build commit: {commit}")
    asset_version = f"{version}-{build}"
    altstore_url = f"https://github.com/{repository}/releases/latest/download/metrolist-anticensor-altstore.json"
    return (
        f"{changes}\n"
        "\n"
        f"{INSTALLATION_MARKER}\n"
        "\n"
        f"Upstream: [{upstream_tag}](https://github.com/{upstream_repository}/releases/tag/{upstream_tag})\n"
        f"Built from [`{commit[:7]}`](https://github.com/{repository}/commit/{commit})\n"
        "\n"
        "<details>\n"
        "<summary>Installation</summary>\n"
        "\n"
        f"- Linux: `Metrolist-Anticensor-linux-x64-{asset_version}.AppImage` with `.zsync` for AppImageUpdate\n"
        f"- Arch Linux: [`metrolist-anticensor-bin`](https://aur.archlinux.org/packages/metrolist-anticensor-bin) or `metrolist-anticensor-bin-{asset_version}-x86_64.pkg.tar.zst`\n"
        f"- Windows: `metrolist-installer-windows-x64-{asset_version}.exe` or portable `Metrolist-Anticensor-windows-x64-{asset_version}.zip`\n"
        "- Android: standard or FOSS APK\n"
        f"- iOS: `Metrolist-Anticensor-ios-{asset_version}.ipa`; [AltStore/SideStore source]({altstore_url})\n"
        "- SHA-256 files accompany the assets.\n"
        "</details>\n"
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--repository", required=True)
    parser.add_argument("--upstream-repository", required=True)
    parser.add_argument("--upstream-tag", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--build", required=True)
    parser.add_argument("--previous-tag", default="")
    parser.add_argument("--changes-out", type=Path, required=True)
    parser.add_argument("--notes-out", type=Path, required=True)
    args = parser.parse_args()

    root = args.root.resolve()
    validate_arguments(
        args.repository,
        args.upstream_repository,
        args.upstream_tag,
        args.version,
        args.build,
        args.previous_tag,
    )
    commit = git(root, "rev-parse", "HEAD").strip()
    tag = f"v{args.version}-{args.build}"
    changes = generate_changes(root, tag, args.previous_tag)
    notes = render_release_notes(
        changes,
        repository=args.repository,
        upstream_repository=args.upstream_repository,
        upstream_tag=args.upstream_tag,
        version=args.version,
        build=args.build,
        commit=commit,
    )
    args.changes_out.parent.mkdir(parents=True, exist_ok=True)
    args.changes_out.write_text(changes + "\n", encoding="utf-8")
    args.notes_out.parent.mkdir(parents=True, exist_ok=True)
    args.notes_out.write_text(notes, encoding="utf-8")


if __name__ == "__main__":
    main()
