#!/usr/bin/env python3
"""Render Homebrew, Scoop, WinGet, and Arch Linux package manager manifests for a release."""

from __future__ import annotations

import argparse
import hashlib
import pathlib
import shutil


def sha256_file(path: pathlib.Path) -> str:
    if not path.is_file():
        raise FileNotFoundError(f"Required release asset not found: {path}")
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def render_template(src: pathlib.Path, dst: pathlib.Path, replacements: dict[str, str]) -> None:
    content = src.read_text(encoding="utf-8")
    for key, val in replacements.items():
        content = content.replace(key, val)
    dst.write_text(content, encoding="utf-8", newline="\n")


def main() -> None:
    parser = argparse.ArgumentParser(description="Render package manager manifests for Flowloom Agent.")
    parser.add_argument("--version", required=True, help="Release version (e.g. 1.0.1)")
    parser.add_argument("--assets-dir", required=True, help="Directory containing built release archives")
    parser.add_argument("--out-dir", required=True, help="Output directory for rendered manifests")
    args = parser.parse_args()

    version = args.version.strip()
    assets_dir = pathlib.Path(args.assets_dir)
    out_dir = pathlib.Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    pkg_root = pathlib.Path(__file__).resolve().parent

    replacements = {
        "__VERSION__": version,
        "__SHA256_LINUX_X86_64__": sha256_file(assets_dir / f"flowloom-agent-{version}-linux-x86_64.tar.gz"),
        "__SHA256_LINUX_ARM64__": sha256_file(assets_dir / f"flowloom-agent-{version}-linux-arm64.tar.gz"),
        "__SHA256_MACOS_ARM64__": sha256_file(assets_dir / f"flowloom-agent-{version}-macos-arm64.tar.gz"),
        "__SHA256_MACOS_X86_64__": sha256_file(assets_dir / f"flowloom-agent-{version}-macos-x86_64.tar.gz"),
        "__SHA256_WINDOWS_X86_64_ZIP__": sha256_file(assets_dir / f"flowloom-agent-{version}-windows-x86_64.zip"),
        "__SHA256_SYSTEMD_UNIT__": sha256_file(pkg_root / "linux" / "flowloomd.service"),
        "__SHA256_ENV_FILE__": sha256_file(pkg_root / "linux" / "flowloom.env"),
    }

    render_template(
        pkg_root / "homebrew" / "flowloom-agent.rb.tmpl",
        out_dir / "flowloom-agent.rb",
        replacements,
    )
    render_template(
        pkg_root / "scoop" / "flowloom-agent.json.tmpl",
        out_dir / "flowloom-agent.json",
        replacements,
    )
    render_template(
        pkg_root / "arch" / "PKGBUILD.tmpl",
        out_dir / "PKGBUILD",
        replacements,
    )
    shutil.copy2(pkg_root / "arch" / "flowloom-agent.install", out_dir / "flowloom-agent.install")

    for name in (
        "HualiNox.FlowloomAgent.yaml",
        "HualiNox.FlowloomAgent.installer.yaml",
        "HualiNox.FlowloomAgent.locale.en-US.yaml",
        "HualiNox.FlowloomAgent.locale.zh-CN.yaml",
    ):
        render_template(
            pkg_root / "winget" / f"{name}.tmpl",
            out_dir / name,
            replacements,
        )

    print(f"Rendered package manager manifests for v{version} into {out_dir}")


if __name__ == "__main__":
    main()
