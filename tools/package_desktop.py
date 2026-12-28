#!/usr/bin/env python3
"""Reproducible packager for Dandelion Reader Desktop releases (Linux AppImage, .deb, Windows .exe).

Usage:
  python3 tools/package_desktop.py --out-dir dist [--go /path/to/go] [--appimagetool /path/to/appimagetool] [--win-jre /path/to/jre-dir] [--skip-windows] [--skip-linux]
"""

from __future__ import annotations

import argparse
import os
import shutil
import stat
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DESKTOP = ROOT / "desktop"
ICO_PATH = DESKTOP / "src/main/resources/dandelion-reader.ico"
PNG_PATH = DESKTOP / "src/main/resources/dandelion-reader.png"
SVG_PATH = DESKTOP / "src/main/resources/dandelion-reader.svg"
APPRUN_PATH = DESKTOP / "packaging/linux/AppRun"


def run(cmd: list[str], cwd: Path = ROOT, env: dict[str, str] | None = None) -> None:
    print("+", " ".join(cmd), flush=True)
    subprocess.run(cmd, cwd=str(cwd), env=env, check=True)


def read_version() -> str:
    build_cfg = (DESKTOP / "src/main/kotlin/app/dandelion/reader/BuildConfig.kt").read_text()
    for line in build_cfg.splitlines():
        if "VERSION_NAME" in line and '"' in line:
            return line.split('"')[1]
    raise RuntimeError("Could not read VERSION_NAME from BuildConfig.kt")


def build_linux(out_dir: Path, appimagetool: str | None, linux_jdk: Path | None) -> None:
    gradle_cmd = ["./gradlew", ":desktop:createDistributable", ":desktop:packageDeb"]
    if linux_jdk is not None:
        if not (linux_jdk / "bin/jpackage").is_file():
            raise RuntimeError(f"Linux JDK missing bin/jpackage in {linux_jdk}")
        # Force jlink to rebuild the runtime image from the requested JDK rather than reusing
        # any stale cached Debian/system OpenJDK runtime image.
        cached_runtime = DESKTOP / "build/compose/tmp/main/runtime"
        if cached_runtime.exists():
            shutil.rmtree(cached_runtime)
        gradle_cmd.append(f"-PdesktopJavaHome={linux_jdk.resolve()}")
    run(gradle_cmd)

    # Copy .deb
    deb_dir = DESKTOP / "build/compose/binaries/main/deb"
    # Older packages may still be present after a version bump.
    deb = deb_dir / f"dandelion-reader_{read_version()}_amd64.deb"
    if not deb.is_file():
        raise RuntimeError(f"Expected release package missing: {deb}")
    deb_out = out_dir / "DandelionReader-Linux-x64.deb"
    shutil.copy2(deb, deb_out)
    print(f"Built {deb_out} ({deb_out.stat().st_size} bytes)")

    # Assemble AppDir
    app_src = DESKTOP / "build/compose/binaries/main/app/Dandelion Reader"
    if not app_src.is_dir():
        raise RuntimeError(f"Distributable not found at {app_src}")

    appdir = DESKTOP / "build/AppDir"
    if appdir.exists():
        shutil.rmtree(appdir)
    (appdir / "usr").mkdir(parents=True)
    shutil.copytree(app_src / "bin", appdir / "usr/bin")
    shutil.copytree(app_src / "lib", appdir / "usr/lib")

    # Verify portable runtime has no distro-specific libjpeg.so.62 / liblcms2.so.2 dependencies
    for so_name, forbidden in [("libjavajpeg.so", "libjpeg.so."), ("liblcms.so", "liblcms2.so.")]:
        so_path = appdir / "usr/lib/runtime/lib" / so_name
        if so_path.is_file():
            ldd_out = subprocess.check_output(["ldd", str(so_path)], text=True, stderr=subprocess.STDOUT)
            if forbidden in ldd_out:
                raise RuntimeError(
                    f"Linux runtime {so_name} links distro-specific {forbidden}! "
                    "Pass --linux-jdk pointing to portable Eclipse Temurin 21.\n" + ldd_out
                )

    # In AppImage, AppRun changes CWD to ~/.local/share/DandelionReader/logs so any JVM
    # crash report lands in the per-user app logs directory rather than /tmp or the user's
    # documents folder. Keep -Xrs and -XX:-CreateCoredumpOnCrash intact.
    cfg_path = appdir / "usr/lib/app/Dandelion Reader.cfg"
    if cfg_path.is_file():
        cfg_lines = cfg_path.read_text().splitlines()
        if "java-options=-Xrs" not in cfg_lines:
            raise RuntimeError(f"Expected java-options=-Xrs in {cfg_path}")
        if "java-options=-XX:-CreateCoredumpOnCrash" not in cfg_lines:
            raise RuntimeError(f"Expected java-options=-XX:-CreateCoredumpOnCrash in {cfg_path}")
        filtered_lines = [line for line in cfg_lines if not line.startswith("java-options=-XX:ErrorFile=")]
        cfg_path.write_text("\n".join(filtered_lines) + "\n")

    # Install hardened AppRun (preloads system libfreetype.so.6 to prevent Skiko FT_* collisions)
    apprun_dst = appdir / "AppRun"
    shutil.copy2(APPRUN_PATH, apprun_dst)
    apprun_dst.chmod(apprun_dst.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

    # Install unified Android-sourced icons (PNG + scalable SVG)
    shutil.copy2(PNG_PATH, appdir / "dandelion-reader.png")
    dir_icon = appdir / ".DirIcon"
    if dir_icon.exists() or dir_icon.is_symlink():
        dir_icon.unlink()
    dir_icon.symlink_to("dandelion-reader.png")

    icon_png_dir = appdir / "usr/share/icons/hicolor/512x512/apps"
    icon_svg_dir = appdir / "usr/share/icons/hicolor/scalable/apps"
    icon_png_dir.mkdir(parents=True, exist_ok=True)
    icon_svg_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(PNG_PATH, icon_png_dir / "dandelion-reader.png")
    shutil.copy2(SVG_PATH, icon_svg_dir / "dandelion-reader.svg")

    desktop_entry = (
        "[Desktop Entry]\n"
        "Type=Application\n"
        "Name=Dandelion Reader\n"
        "Comment=A quiet, native reader for Books and Manga\n"
        "Exec=AppRun %U\n"
        "Icon=dandelion-reader\n"
        "Categories=Office;Education;Viewer;\n"
        "MimeType=application/pdf;application/epub+zip;\n"
        "Terminal=false\n"
    )
    (appdir / "dandelion-reader.desktop").write_text(desktop_entry)

    tool = appimagetool or shutil.which("appimagetool")
    if not tool:
        raise RuntimeError("appimagetool not found; pass --appimagetool /path/to/appimagetool")

    appimage_out = out_dir / "DandelionReader-Linux-x64.AppImage"
    env = os.environ.copy()
    env["ARCH"] = "x86_64"
    tool_dir = str(Path(tool).resolve().parent)
    env["PATH"] = f"{tool_dir}:{env.get('PATH', '')}"
    run([tool, "--no-appstream", str(appdir), str(appimage_out)], env=env)
    appimage_out.chmod(appimage_out.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    print(f"Built {appimage_out} ({appimage_out.stat().st_size} bytes)")


def build_windows(out_dir: Path, go_bin: str | None, win_jre_dir: Path, version: str) -> None:
    if not (win_jre_dir / "bin/javaw.exe").is_file():
        raise RuntimeError(f"Windows JRE missing bin/javaw.exe in {win_jre_dir}")

    go = go_bin or shutil.which("go")
    if not go:
        raise RuntimeError("Go compiler not found; pass --go /path/to/go")

    # Stage and verify all Windows JARs (with content-hashed unique names)
    run(["./gradlew", ":desktop:stageWindowsLibs"])
    staged_lib = DESKTOP / "build/windows-stage/lib"

    # Generate Windows PE `.syso` resource objects embedding our multi-res Android icon
    launcher_dir = DESKTOP / "packaging/windows/launcher"
    installer_dir = DESKTOP / "packaging/windows/installer"
    launcher_syso = launcher_dir / "rsrc_windows_amd64.syso"
    installer_syso = installer_dir / "rsrc_windows_amd64.syso"
    payload_zip_path = installer_dir / "payload.zip"

    try:
        run([sys.executable, str(ROOT / "tools/ico_to_syso.py"), str(ICO_PATH), str(launcher_syso)])
        run([sys.executable, str(ROOT / "tools/ico_to_syso.py"), str(ICO_PATH), str(installer_syso)])

        go_env = os.environ.copy()
        go_env.update({"GOOS": "windows", "GOARCH": "amd64", "CGO_ENABLED": "0"})

        launcher_exe = DESKTOP / "build/windows-stage/DandelionReader.exe"
        run(
            [go, "build", "-ldflags", "-H=windowsgui -s -w", "-o", str(launcher_exe), "."],
            cwd=launcher_dir,
            env=go_env,
        )

        # Build payload.zip with DandelionReader.exe, dandelion-reader.ico, lib/, and runtime/
        with zipfile.ZipFile(payload_zip_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
            zf.write(launcher_exe, "DandelionReader.exe")
            zf.write(ICO_PATH, "dandelion-reader.ico")
            for jar in sorted(staged_lib.glob("*.jar")):
                zf.write(jar, f"lib/{jar.name}")
            for path in sorted(win_jre_dir.rglob("*")):
                if path.is_file():
                    rel = path.relative_to(win_jre_dir).as_posix()
                    zf.write(path, f"runtime/{rel}")

        setup_out = out_dir / "DandelionReader-Setup-Windows-x64.exe"
        run(
            [
                go,
                "build",
                "-ldflags",
                f"-H=windowsgui -s -w -X main.appVersion={version}",
                "-o",
                str(setup_out),
                ".",
            ],
            cwd=installer_dir,
            env=go_env,
        )
        print(f"Built {setup_out} ({setup_out.stat().st_size} bytes)")
    finally:
        # Remove generated build artifacts from source tree so git working tree stays clean
        for tmp in (launcher_syso, installer_syso, payload_zip_path):
            if tmp.exists():
                tmp.unlink()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument("--go", dest="go_bin", default=None)
    parser.add_argument("--appimagetool", default=None)
    parser.add_argument("--linux-jdk", type=Path, default=None)
    parser.add_argument("--win-jre", type=Path, default=None)
    parser.add_argument("--skip-linux", action="store_true")
    parser.add_argument("--skip-windows", action="store_true")
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    version = read_version()
    print(f"Packaging Dandelion Reader v{version} -> {args.out_dir}")

    # Always regenerate icons from branding/dandelion-reader.svg first
    run(["./gradlew", ":desktop:generateWindowsIcon"])

    if not args.skip_linux:
        build_linux(args.out_dir, args.appimagetool, args.linux_jdk)
    if not args.skip_windows:
        if args.win_jre is None:
            raise RuntimeError("--win-jre is required unless --skip-windows is set")
        build_windows(args.out_dir, args.go_bin, args.win_jre, version)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
