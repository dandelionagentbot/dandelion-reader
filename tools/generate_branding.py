"""Reproduce the Dandelion Reader vector branding and Android adaptive icon wrappers.

The primary full-color master artwork lives at `branding/dandelion-reader.png` (1024x1024).
Run `./gradlew :desktop:generateWindowsIcon` to regenerate all raster & SVG icon derivatives
for Android (adaptive foreground mipmaps + in-app `dandelion_mark.png`), Linux (`dandelion-reader.png`
& `.svg`), and Windows (`dandelion-reader.ico`), and run this script to regenerate the Android
adaptive XML wrappers, matching emerald background gradient, and Material You monochrome vector.
"""

import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def polar(cx: float, cy: float, angle_deg: float, radius: float) -> tuple[float, float]:
    rad = math.radians(angle_deg)
    return cx + math.cos(rad) * radius, cy + math.sin(rad) * radius


def fmt(v: float) -> str:
    return f"{v:.2f}".rstrip("0").rstrip(".")


def mono_seed(x: float, y: float, tilt_deg: float, length: float = 4.6, wing: float = 3.0) -> tuple[str, str, str]:
    """Return (achene_teardrop, stem, airy_plume) for a refined Material You dandelion seed."""
    tx, ty = polar(x, y, tilt_deg, length)
    # Delicate three-ray open fan (graceful dandelion parachute instead of heavy bar)
    l_end = polar(tx, ty, tilt_deg - 48, wing)
    r_end = polar(tx, ty, tilt_deg + 48, wing)
    m_end = polar(tx, ty, tilt_deg, wing * 0.92)
    l_mid = polar(tx, ty, tilt_deg - 24, wing * 0.96)
    r_mid = polar(tx, ty, tilt_deg + 24, wing * 0.96)
    bx, by = polar(x, y, tilt_deg + 180, 1.9)
    p1x, p1y = polar((x + bx) / 2, (y + by) / 2, tilt_deg + 90, 0.78)
    p2x, p2y = polar((x + bx) / 2, (y + by) / 2, tilt_deg - 90, 0.78)
    achene = (
        f"M{fmt(x)} {fmt(y)} Q{fmt(p1x)} {fmt(p1y)} {fmt(bx)} {fmt(by)} "
        f"Q{fmt(p2x)} {fmt(p2y)} {fmt(x)} {fmt(y)} Z"
    )
    stem = f"M{fmt(x)} {fmt(y)} L{fmt(tx)} {fmt(ty)}"
    plume = (
        f"M{fmt(tx)} {fmt(ty)} L{fmt(l_end[0])} {fmt(l_end[1])} "
        f"M{fmt(tx)} {fmt(ty)} L{fmt(l_mid[0])} {fmt(l_mid[1])} "
        f"M{fmt(tx)} {fmt(ty)} L{fmt(m_end[0])} {fmt(m_end[1])} "
        f"M{fmt(tx)} {fmt(ty)} L{fmt(r_mid[0])} {fmt(r_mid[1])} "
        f"M{fmt(tx)} {fmt(ty)} L{fmt(r_end[0])} {fmt(r_end[1])}"
    )
    return achene, stem, plume


def build_monochrome_geometry() -> dict:
    """Clean, high-legibility 3/4 angled open volume with turning right page and drifting seeds.

    Framed inside Android's 66dp adaptive safe circle (center 54,54; r=33).
    """
    # Left spread page (calm open page resting at a graceful 3/4 tilt)
    left_page = (
        "M29.2 57.2 C36.2 52.6 43.8 52.2 50.0 56.8 "
        "L58.2 70.0 C50.8 67.6 42.4 69.4 35.4 73.8 Z"
    )
    # Right rising / turning top page sweeping gracefully upward
    right_top_page = (
        "M51.8 56.0 C53.0 48.8 57.0 44.2 62.6 42.2 "
        "L72.0 53.6 C65.8 56.2 61.0 61.4 59.8 68.8 Z"
    )
    # Right lower fanned pages grounding the volume
    right_lower_page = (
        "M61.8 69.2 C66.8 64.0 72.6 61.0 79.0 60.2 "
        "L75.6 55.8 C70.2 57.0 65.2 60.6 61.6 66.0 Z"
    )
    # Crisp bottom cover spine cradle tying left and right boards cleanly together
    cover_cradle = (
        "M28.0 59.8 L35.2 76.0 C42.8 72.0 50.8 70.6 58.0 73.0 "
        "C59.6 73.6 61.0 73.2 62.2 72.2 C68.2 67.6 74.4 65.0 80.6 63.8 "
        "L79.6 61.6 C73.4 62.8 67.2 65.6 61.6 70.4 C60.8 71.0 59.6 71.2 58.6 70.8 "
        "C51.0 68.2 42.8 69.8 35.8 73.6 L29.2 58.8 Z"
    )
    # Four delicate airborne dandelion seeds lifting off the turning page toward upper right
    seeds = [
        mono_seed(64.4, 38.6, tilt_deg=-48, length=4.8, wing=2.8),
        mono_seed(72.6, 34.4, tilt_deg=-40, length=4.4, wing=2.6),
        mono_seed(72.4, 44.4, tilt_deg=-28, length=4.2, wing=2.5),
        mono_seed(56.8, 37.2, tilt_deg=-64, length=4.0, wing=2.4),
    ]
    return {
        "left_page": left_page,
        "right_top_page": right_top_page,
        "right_lower_page": right_lower_page,
        "cover_cradle": cover_cradle,
        "seeds": seeds,
    }


def generate_background_vector() -> str:
    """Diagonal deep forest-emerald backdrop pixel-matched to branding/dandelion-reader.png edges."""
    return """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0 0 H108 V108 H0 Z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="0"
                android:startY="0"
                android:endX="108"
                android:endY="108">
                <item android:offset="0.0" android:color="#FF294A3F" />
                <item android:offset="0.50" android:color="#FF1A312B" />
                <item android:offset="1.0" android:color="#FF0E1A18" />
            </gradient>
        </aapt:attr>
    </path>
</vector>
"""


def generate_monochrome_vector(g: dict) -> str:
    seed_bodies = " ".join(s[0] for s in g["seeds"])
    seed_stems = " ".join(s[1] for s in g["seeds"])
    seed_plumes = " ".join(s[2] for s in g["seeds"])
    return f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="{g['left_page']}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{g['right_top_page']}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{g['right_lower_page']}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{g['cover_cradle']}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{seed_stems}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.0" android:strokeLineCap="round" />
    <path android:pathData="{seed_plumes}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="0.72" android:strokeLineCap="round" />
    <path android:pathData="{seed_bodies}" android:fillColor="#FFFFFFFF" />
</vector>
"""


def generate_monochrome_svg(g: dict) -> str:
    seed_bodies = " ".join(s[0] for s in g["seeds"])
    seed_stems = " ".join(s[1] for s in g["seeds"])
    seed_plumes = " ".join(s[2] for s in g["seeds"])
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" role="img" aria-labelledby="title">
  <title id="title">Dandelion Reader — monochrome mark</title>
  <path d="{g['left_page']}" fill="#F0EEE4"/>
  <path d="{g['right_top_page']}" fill="#F0EEE4"/>
  <path d="{g['right_lower_page']}" fill="#F0EEE4"/>
  <path d="{g['cover_cradle']}" fill="#F0EEE4"/>
  <path d="{seed_stems}" fill="none" stroke="#F0EEE4" stroke-width="1.0" stroke-linecap="round"/>
  <path d="{seed_plumes}" fill="none" stroke="#F0EEE4" stroke-width="0.72" stroke-linecap="round"/>
  <path d="{seed_bodies}" fill="#F0EEE4"/>
</svg>
"""


if __name__ == "__main__":
    g = build_monochrome_geometry()
    brand = ROOT / "branding"
    brand.mkdir(exist_ok=True)
    drawables = ROOT / "app/src/main/res/drawable"
    drawables.mkdir(parents=True, exist_ok=True)

    (brand / "dandelion-reader-monochrome.svg").write_text(generate_monochrome_svg(g))
    (drawables / "ic_launcher_background.xml").write_text(generate_background_vector())
    (drawables / "dandelion_monochrome.xml").write_text(generate_monochrome_vector(g))

    folder = ROOT / "app/src/main/res/mipmap-anydpi"
    folder.mkdir(parents=True, exist_ok=True)
    xml = (
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
        '    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>\n'
        '    <monochrome android:drawable="@drawable/dandelion_monochrome"/>\n'
        "</adaptive-icon>\n"
    )
    for name in ["ic_launcher.xml", "ic_launcher_round.xml"]:
        (folder / name).write_text(xml)
    print("Updated Android adaptive icon XMLs, background gradient, and monochrome vectors.")
