"""Reproduce the original, editable Dandelion Reader identity and Android adaptive vectors.

Uses only the Python standard library so branding assets stay deterministic and inspectable.
"""
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

# Dandelion seed-head center — balanced inside the 66dp adaptive safe circle (center 54, 54; r=33).
CX, CY = 49.5, 41.5


def polar(cx: float, cy: float, angle_deg: float, radius: float) -> tuple[float, float]:
    rad = math.radians(angle_deg)
    return cx + math.cos(rad) * radius, cy + math.sin(rad) * radius


def fmt(v: float) -> str:
    return f"{v:.2f}".rstrip("0").rstrip(".")


def umbrella_tuft(
    cx: float,
    cy: float,
    angle_deg: float,
    r_start: float,
    r_end: float,
    wing: float = 3.2,
    spread_deg: float = 48.0,
) -> tuple[str, str, str]:
    """Return (spoke, curved_umbrella_arc, center_wisp) for a graceful botanical dandelion filament."""
    x0, y0 = polar(cx, cy, angle_deg, r_start)
    x1, y1 = polar(cx, cy, angle_deg, r_end)
    # Control point slightly inward so the umbrella cup opens gracefully outward.
    qx, qy = polar(cx, cy, angle_deg, r_end - wing * 0.12)
    lx, ly = polar(x1, y1, angle_deg - spread_deg, wing)
    rx, ry = polar(x1, y1, angle_deg + spread_deg, wing)
    mx, my = polar(x1, y1, angle_deg, wing * 0.72)
    spoke = f"M{fmt(x0)} {fmt(y0)} L{fmt(x1)} {fmt(y1)}"
    arc = f"M{fmt(lx)} {fmt(ly)} Q{fmt(qx)} {fmt(qy)} {fmt(rx)} {fmt(ry)}"
    wisp = f"M{fmt(x1)} {fmt(y1)} L{fmt(mx)} {fmt(my)}"
    return spoke, arc, wisp


def drifting_seed(x: float, y: float, tilt_deg: float, length: float = 5.0, wing: float = 3.2) -> tuple[str, str, str]:
    """Return (seed_teardrop, stem, curved_parachute) for an airborne dandelion seed."""
    tx, ty = polar(x, y, tilt_deg, length)
    qx, qy = polar(x, y, tilt_deg, length - wing * 0.10)
    lx, ly = polar(tx, ty, tilt_deg - 46, wing)
    rx, ry = polar(tx, ty, tilt_deg + 46, wing)
    mx, my = polar(tx, ty, tilt_deg, wing * 0.72)
    # Delicate elongated golden achene teardrop opposite the parachute direction.
    bx, by = polar(x, y, tilt_deg + 180, 2.2)
    p1x, p1y = polar((x + bx) / 2, (y + by) / 2, tilt_deg + 90, 1.0)
    p2x, p2y = polar((x + bx) / 2, (y + by) / 2, tilt_deg - 90, 1.0)
    seed = (
        f"M{fmt(x)} {fmt(y)} Q{fmt(p1x)} {fmt(p1y)} {fmt(bx)} {fmt(by)} "
        f"Q{fmt(p2x)} {fmt(p2y)} {fmt(x)} {fmt(y)} Z"
    )
    stem = f"M{fmt(x)} {fmt(y)} L{fmt(tx)} {fmt(ty)}"
    plume = f"M{fmt(lx)} {fmt(ly)} Q{fmt(qx)} {fmt(qy)} {fmt(rx)} {fmt(ry)} M{fmt(tx)} {fmt(ty)} L{fmt(mx)} {fmt(my)}"
    return seed, stem, plume


def circle_path(cx: float, cy: float, r: float) -> str:
    return (
        f"M{fmt(cx - r)} {fmt(cy)} "
        f"A{fmt(r)} {fmt(r)} 0 1 0 {fmt(cx + r)} {fmt(cy)} "
        f"A{fmt(r)} {fmt(r)} 0 1 0 {fmt(cx - r)} {fmt(cy)} Z"
    )


def build_geometry():
    # Open book geometry: comfortably inside the circular safe zone (r <= 30.5 from 54,54).
    book_shadow = "M29 77.2 C40 81.8 68 81.8 79 77.2 C69 80.5 39 80.5 29 77.2 Z"
    cover_left = "M54 78.2 C45.8 73.6 36.2 72.1 27.2 73.0 L27.2 59.8 C36.5 58.7 46 61.0 54 66.2 Z"
    cover_right = "M54 78.2 C62.2 73.6 71.8 72.1 80.8 73.0 L80.8 59.8 C71.5 58.7 62 61.0 54 66.2 Z"
    stack_left = "M54 76.5 C46.4 71.9 37.4 70.6 29.0 71.4 L29.0 59.0 C37.4 57.9 46.4 60.0 54 65.0 Z"
    stack_right = "M54 76.5 C61.6 71.9 70.6 70.6 79.0 71.4 L79.0 59.0 C70.6 57.9 61.6 60.0 54 65.0 Z"
    page_left = "M54 74.8 C46.8 69.8 38.2 68.4 30.2 69.3 L30.2 57.3 C38.2 56.1 46.8 58.2 54 63.6 Z"
    page_right = "M54 74.8 C61.2 69.8 69.8 68.4 77.8 69.3 L77.8 57.3 C69.8 56.1 61.2 58.2 54 63.6 Z"
    page_rim_left = "M30.8 57.6 C38.5 56.4 46.8 58.5 53.5 63.6"
    page_rim_right = "M77.2 57.6 C69.5 56.4 61.2 58.5 54.5 63.6"
    page_lines = (
        "M34.2 61.2 C39.6 60.8 45.0 62.1 49.4 64.9 "
        "M34.2 64.9 C39.6 64.6 45.0 65.9 49.4 68.6 "
        "M73.8 61.2 C68.4 60.8 63.0 62.1 58.6 64.9 "
        "M73.8 64.9 C68.4 64.6 63.0 65.9 58.6 68.6"
    )
    spine_crease = "M54 63.6 L54 75.0"
    bookmark_ribbon = "M52.3 74.8 L55.7 74.8 L55.4 79.5 L54 78.3 L52.6 79.5 Z"

    # Graceful organic stem rising from the book's center spine.
    stem = "M54 64.6 C53.8 56.8 51.6 50.8 49.8 44.5"
    calyx = "M46.9 44.1 Q49.7 46.5 52.5 44.1 Q49.7 45.1 46.9 44.1 Z"

    # Outer dandelion crown: 10 finely proportioned rays with open upper-right breeze gap and clean stem clearance.
    outer_angles = [-76, -104, -132, -160, 172, 144, 118, 62, 36, 12]
    outer_spokes, outer_arcs, outer_wisps, outer_dots = [], [], [], []
    for idx, angle in enumerate(outer_angles):
        r_end = 12.6 if idx % 2 == 0 else 11.7
        s, a, w = umbrella_tuft(CX, CY, angle, 3.6, r_end, wing=2.85, spread_deg=48)
        outer_spokes.append(s)
        outer_arcs.append(a)
        outer_wisps.append(w)
        dx, dy = polar(CX, CY, angle, 4.9)
        outer_dots.append(circle_path(dx, dy, 0.55))

    # Inner secondary ring for airy botanical fullness.
    inner_angles = [-90, -118, -146, -174, 158, 131, 49]
    inner_spokes, inner_arcs = [], []
    for angle in inner_angles:
        s, a, _ = umbrella_tuft(CX, CY, angle, 3.4, 8.2, wing=2.0, spread_deg=46)
        inner_spokes.append(s)
        inner_arcs.append(a)

    # Three airborne seeds drifting gently along a breezy upward-right curve with crisp spacing.
    seeds = [
        drifting_seed(63.8, 38.2, tilt_deg=-46, length=4.6, wing=2.8),
        drifting_seed(73.6, 30.8, tilt_deg=-36, length=4.1, wing=2.5),
        drifting_seed(70.5, 45.6, tilt_deg=-24, length=3.8, wing=2.3),
    ]

    # Crisp Material You monochrome silhouette (bold, clean negative space, zero muddy tips).
    mono_page_left = "M52.5 75.6 C45.4 70.8 36.8 69.4 28.6 70.4 L28.6 56.8 C37.0 55.6 45.8 57.8 52.5 63.6 Z"
    mono_page_right = "M55.5 75.6 C62.6 70.8 71.2 69.4 79.4 70.4 L79.4 56.8 C71.0 55.6 62.2 57.8 55.5 63.6 Z"
    mono_stem = "M54 62.2 C53.8 55.4 51.6 50.2 49.8 44.6"
    mono_angles = [-76, -110, -144, -178, 148, 118, 62, 30]
    mono_spokes, mono_arcs = [], []
    for angle in mono_angles:
        s, a, _ = umbrella_tuft(CX, CY, angle, 3.8, 12.4, wing=3.0, spread_deg=50)
        mono_spokes.append(s)
        mono_arcs.append(a)
    mono_seeds = [
        drifting_seed(64.2, 37.8, tilt_deg=-44, length=4.7, wing=2.9),
        drifting_seed(74.0, 30.6, tilt_deg=-34, length=4.1, wing=2.55),
    ]

    return {
        "book_shadow": book_shadow,
        "cover_left": cover_left,
        "cover_right": cover_right,
        "stack_left": stack_left,
        "stack_right": stack_right,
        "page_left": page_left,
        "page_right": page_right,
        "page_rim_left": page_rim_left,
        "page_rim_right": page_rim_right,
        "page_lines": page_lines,
        "spine_crease": spine_crease,
        "bookmark_ribbon": bookmark_ribbon,
        "stem": stem,
        "calyx": calyx,
        "outer_spokes": " ".join(outer_spokes),
        "outer_arcs": " ".join(outer_arcs),
        "outer_wisps": " ".join(outer_wisps),
        "outer_dots": " ".join(outer_dots),
        "inner_spokes": " ".join(inner_spokes),
        "inner_arcs": " ".join(inner_arcs),
        "seeds": seeds,
        "mono_page_left": mono_page_left,
        "mono_page_right": mono_page_right,
        "mono_stem": mono_stem,
        "mono_spokes": " ".join(mono_spokes),
        "mono_arcs": " ".join(mono_arcs),
        "mono_seeds": mono_seeds,
    }


def generate_background_vector() -> str:
    return f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0 0 H108 V108 H0 Z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="14"
                android:startY="8"
                android:endX="96"
                android:endY="102">
                <item android:offset="0.0" android:color="#FF254037" />
                <item android:offset="0.50" android:color="#FF152722" />
                <item android:offset="1.0" android:color="#FF0A1211" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="M0 0 H108 V108 H0 Z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="radial"
                android:centerX="{fmt(CX + 2.5)}"
                android:centerY="{fmt(CY + 0.5)}"
                android:gradientRadius="50">
                <item android:offset="0.0" android:color="#60EDD49A" />
                <item android:offset="0.34" android:color="#2E96BD9B" />
                <item android:offset="0.70" android:color="#10496E5C" />
                <item android:offset="1.0" android:color="#00000000" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="M0 0 H108 V108 H0 Z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="radial"
                android:centerX="54"
                android:centerY="70"
                android:gradientRadius="34">
                <item android:offset="0.0" android:color="#26C8D9C1" />
                <item android:offset="1.0" android:color="#00000000" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="{circle_path(30, 31, 0.95)}" android:fillColor="#36F5E4B8" />
    <path android:pathData="{circle_path(78, 29, 0.85)}" android:fillColor="#40F5E4B8" />
    <path android:pathData="{circle_path(77, 51, 0.75)}" android:fillColor="#2AC8D9C1" />
    <path android:pathData="{circle_path(31, 49, 0.65)}" android:fillColor="#26C8D9C1" />
</vector>
"""


def generate_foreground_vector(g: dict) -> str:
    seed_bodies = " ".join(s[0] for s in g["seeds"])
    seed_stems = " ".join(s[1] for s in g["seeds"])
    seed_plumes = " ".join(s[2] for s in g["seeds"])
    return f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <!-- Soft luminous puffball aura -->
    <path android:pathData="{circle_path(CX, CY, 18.0)}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="radial"
                android:centerX="{fmt(CX)}"
                android:centerY="{fmt(CY)}"
                android:gradientRadius="18.0">
                <item android:offset="0.0" android:color="#50FCF0D2" />
                <item android:offset="0.52" android:color="#20D7E3CA" />
                <item android:offset="1.0" android:color="#00000000" />
            </gradient>
        </aapt:attr>
    </path>

    <!-- Grounding shadow under the open book -->
    <path android:pathData="{g['book_shadow']}" android:fillColor="#4D050909" />

    <!-- Hardcover book boards -->
    <path android:pathData="{g['cover_left']}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="27"
                android:startY="60"
                android:endX="54"
                android:endY="78">
                <item android:offset="0.0" android:color="#FF4C7162" />
                <item android:offset="1.0" android:color="#FF2C463D" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="{g['cover_right']}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="54"
                android:startY="60"
                android:endX="81"
                android:endY="78">
                <item android:offset="0.0" android:color="#FF3B5A4E" />
                <item android:offset="1.0" android:color="#FF213630" />
            </gradient>
        </aapt:attr>
    </path>

    <!-- Lower stacked page edges -->
    <path android:pathData="{g['stack_left']}" android:fillColor="#FF9CB49F" />
    <path android:pathData="{g['stack_right']}" android:fillColor="#FF829B88" />

    <!-- Sculpted illuminated open pages -->
    <path android:pathData="{g['page_left']}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="53"
                android:startY="57"
                android:endX="30"
                android:endY="70">
                <item android:offset="0.0" android:color="#FFFAF6EA" />
                <item android:offset="0.62" android:color="#FFE4ECDC" />
                <item android:offset="1.0" android:color="#FFC5D7BE" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="{g['page_right']}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="55"
                android:startY="57"
                android:endX="78"
                android:endY="70">
                <item android:offset="0.0" android:color="#FFECE9DC" />
                <item android:offset="0.62" android:color="#FFCCDAC5" />
                <item android:offset="1.0" android:color="#FFA9C1AC" />
            </gradient>
        </aapt:attr>
    </path>

    <!-- Subtle page lines, crest highlights, spine, and ribbon bookmark -->
    <path android:pathData="{g['page_lines']}" android:fillColor="#00000000" android:strokeColor="#48445C51" android:strokeWidth="0.95" android:strokeLineCap="round" />
    <path android:pathData="{g['page_rim_left']}" android:fillColor="#00000000" android:strokeColor="#D8FFFDF6" android:strokeWidth="0.9" android:strokeLineCap="round" />
    <path android:pathData="{g['page_rim_right']}" android:fillColor="#00000000" android:strokeColor="#A4F5F2E6" android:strokeWidth="0.9" android:strokeLineCap="round" />
    <path android:pathData="{g['spine_crease']}" android:fillColor="#00000000" android:strokeColor="#663E554B" android:strokeWidth="1.15" android:strokeLineCap="round" />
    <path android:pathData="{g['bookmark_ribbon']}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="54"
                android:startY="74.8"
                android:endX="54"
                android:endY="79.5">
                <item android:offset="0.0" android:color="#FFECD08E" />
                <item android:offset="1.0" android:color="#FFC39E55" />
            </gradient>
        </aapt:attr>
    </path>

    <!-- Dandelion stem rising from the book spine -->
    <path android:pathData="{g['stem']}" android:fillColor="#00000000" android:strokeWidth="2.25" android:strokeLineCap="round">
        <aapt:attr name="android:strokeColor">
            <gradient
                android:type="linear"
                android:startX="50"
                android:startY="44"
                android:endX="54"
                android:endY="65">
                <item android:offset="0.0" android:color="#FFF3DC9F" />
                <item android:offset="0.6" android:color="#FFD4B879" />
                <item android:offset="1.0" android:color="#FF9A865A" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="{g['calyx']}" android:fillColor="#FF97B593" />

    <!-- Inner feathery dandelion rays -->
    <path android:pathData="{g['inner_spokes']}" android:fillColor="#00000000" android:strokeColor="#9CEAE6D8" android:strokeWidth="0.85" android:strokeLineCap="round" />
    <path android:pathData="{g['inner_arcs']}" android:fillColor="#00000000" android:strokeColor="#B4F5F1E4" android:strokeWidth="0.9" android:strokeLineCap="round" />

    <!-- Outer luminous dandelion spokes, curved umbrella plumes, and golden achene tips -->
    <path android:pathData="{g['outer_spokes']}" android:fillColor="#00000000" android:strokeColor="#E8F5F1E4" android:strokeWidth="1.05" android:strokeLineCap="round" />
    <path android:pathData="{g['outer_arcs']}" android:fillColor="#00000000" android:strokeColor="#FFFDFBF3" android:strokeWidth="1.15" android:strokeLineCap="round" />
    <path android:pathData="{g['outer_wisps']}" android:fillColor="#00000000" android:strokeColor="#C8FBF8EE" android:strokeWidth="0.85" android:strokeLineCap="round" />
    <path android:pathData="{g['outer_dots']}" android:fillColor="#FFE5C478" />

    <!-- Warm golden dandelion heart -->
    <path android:pathData="{circle_path(CX, CY, 3.4)}">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="radial"
                android:centerX="{fmt(CX - 0.8)}"
                android:centerY="{fmt(CY - 0.8)}"
                android:gradientRadius="4.0">
                <item android:offset="0.0" android:color="#FFFFF7DE" />
                <item android:offset="0.55" android:color="#FFEAC97E" />
                <item android:offset="1.0" android:color="#FFB18E46" />
            </gradient>
        </aapt:attr>
    </path>

    <!-- Drifting golden-ivory dandelion seeds taking flight -->
    <path android:pathData="{seed_stems}" android:fillColor="#00000000" android:strokeColor="#ECF5F0DF" android:strokeWidth="1.0" android:strokeLineCap="round" />
    <path android:pathData="{seed_plumes}" android:fillColor="#00000000" android:strokeColor="#FFFDF8EC" android:strokeWidth="1.05" android:strokeLineCap="round" />
    <path android:pathData="{seed_bodies}" android:fillColor="#FFECCA7B" />
    <path android:pathData="{circle_path(60.5, 31.5, 0.85)}" android:fillColor="#C4F7E5B4" />
    <path android:pathData="{circle_path(74.8, 39.2, 0.7)}" android:fillColor="#9AF7E5B4" />
</vector>
"""


def generate_monochrome_vector(g: dict) -> str:
    seed_bodies = " ".join(s[0] for s in g["mono_seeds"])
    seed_stems = " ".join(s[1] for s in g["mono_seeds"])
    seed_plumes = " ".join(s[2] for s in g["mono_seeds"])
    return f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="{g['mono_page_left']}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{g['mono_page_right']}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{g['mono_stem']}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="2.5" android:strokeLineCap="round" />
    <path android:pathData="{g['mono_spokes']}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.45" android:strokeLineCap="round" />
    <path android:pathData="{g['mono_arcs']}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.55" android:strokeLineCap="round" />
    <path android:pathData="{circle_path(CX, CY, 3.6)}" android:fillColor="#FFFFFFFF" />
    <path android:pathData="{seed_stems}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.35" android:strokeLineCap="round" />
    <path android:pathData="{seed_plumes}" android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.45" android:strokeLineCap="round" />
    <path android:pathData="{seed_bodies}" android:fillColor="#FFFFFFFF" />
</vector>
"""


def generate_color_svg(g: dict) -> str:
    seed_bodies = " ".join(s[0] for s in g["seeds"])
    seed_stems = " ".join(s[1] for s in g["seeds"])
    seed_plumes = " ".join(s[2] for s in g["seeds"])
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" role="img" aria-labelledby="title">
  <title id="title">Dandelion Reader — pages taking flight</title>
  <defs>
    <linearGradient id="bg" x1="14" y1="8" x2="96" y2="102" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#254037"/>
      <stop offset="50%" stop-color="#152722"/>
      <stop offset="100%" stop-color="#0A1211"/>
    </linearGradient>
    <radialGradient id="lantern" cx="{fmt(CX + 2.5)}" cy="{fmt(CY + 0.5)}" r="50" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#EDD49A" stop-opacity="0.38"/>
      <stop offset="34%" stop-color="#96BD9B" stop-opacity="0.18"/>
      <stop offset="70%" stop-color="#496E5C" stop-opacity="0.06"/>
      <stop offset="100%" stop-color="#000000" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="bookGlow" cx="54" cy="70" r="34" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#C8D9C1" stop-opacity="0.15"/>
      <stop offset="100%" stop-color="#000000" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="aura" cx="{fmt(CX)}" cy="{fmt(CY)}" r="18" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#FCF0D2" stop-opacity="0.31"/>
      <stop offset="52%" stop-color="#D7E3CA" stop-opacity="0.13"/>
      <stop offset="100%" stop-color="#000000" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="coverL" x1="27" y1="60" x2="54" y2="78" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#4C7162"/>
      <stop offset="100%" stop-color="#2C463D"/>
    </linearGradient>
    <linearGradient id="coverR" x1="54" y1="60" x2="81" y2="78" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#3B5A4E"/>
      <stop offset="100%" stop-color="#213630"/>
    </linearGradient>
    <linearGradient id="pageL" x1="53" y1="57" x2="30" y2="70" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#FAF6EA"/>
      <stop offset="62%" stop-color="#E4ECDC"/>
      <stop offset="100%" stop-color="#C5D7BE"/>
    </linearGradient>
    <linearGradient id="pageR" x1="55" y1="57" x2="78" y2="70" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#ECE9DC"/>
      <stop offset="62%" stop-color="#CCDAC5"/>
      <stop offset="100%" stop-color="#A9C1AC"/>
    </linearGradient>
    <linearGradient id="ribbonG" x1="54" y1="74.8" x2="54" y2="79.5" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#ECD08E"/>
      <stop offset="100%" stop-color="#C39E55"/>
    </linearGradient>
    <linearGradient id="stemG" x1="50" y1="44" x2="54" y2="65" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#F3DC9F"/>
      <stop offset="60%" stop-color="#D4B879"/>
      <stop offset="100%" stop-color="#9A865A"/>
    </linearGradient>
    <radialGradient id="heart" cx="{fmt(CX - 0.8)}" cy="{fmt(CY - 0.8)}" r="4.0" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#FFF7DE"/>
      <stop offset="55%" stop-color="#EAC97E"/>
      <stop offset="100%" stop-color="#B18E46"/>
    </radialGradient>
  </defs>
  <rect width="108" height="108" fill="url(#bg)"/>
  <rect width="108" height="108" fill="url(#lantern)"/>
  <rect width="108" height="108" fill="url(#bookGlow)"/>
  <circle cx="30" cy="31" r="0.95" fill="#F5E4B8" opacity="0.21"/>
  <circle cx="78" cy="29" r="0.85" fill="#F5E4B8" opacity="0.25"/>
  <circle cx="77" cy="51" r="0.75" fill="#C8D9C1" opacity="0.16"/>
  <circle cx="31" cy="49" r="0.65" fill="#C8D9C1" opacity="0.15"/>
  <circle cx="{fmt(CX)}" cy="{fmt(CY)}" r="18" fill="url(#aura)"/>
  <path d="{g['book_shadow']}" fill="#050909" opacity="0.30"/>
  <path d="{g['cover_left']}" fill="url(#coverL)"/>
  <path d="{g['cover_right']}" fill="url(#coverR)"/>
  <path d="{g['stack_left']}" fill="#9CB49F"/>
  <path d="{g['stack_right']}" fill="#829B88"/>
  <path d="{g['page_left']}" fill="url(#pageL)"/>
  <path d="{g['page_right']}" fill="url(#pageR)"/>
  <path d="{g['page_lines']}" fill="none" stroke="#445C51" stroke-opacity="0.28" stroke-width="0.95" stroke-linecap="round"/>
  <path d="{g['page_rim_left']}" fill="none" stroke="#FFFDF6" stroke-opacity="0.85" stroke-width="0.9" stroke-linecap="round"/>
  <path d="{g['page_rim_right']}" fill="none" stroke="#F5F2E6" stroke-opacity="0.64" stroke-width="0.9" stroke-linecap="round"/>
  <path d="{g['spine_crease']}" fill="none" stroke="#3E554B" stroke-opacity="0.40" stroke-width="1.15" stroke-linecap="round"/>
  <path d="{g['bookmark_ribbon']}" fill="url(#ribbonG)"/>
  <path d="{g['stem']}" fill="none" stroke="url(#stemG)" stroke-width="2.25" stroke-linecap="round"/>
  <path d="{g['calyx']}" fill="#97B593"/>
  <path d="{g['inner_spokes']}" fill="none" stroke="#EAE6D8" stroke-opacity="0.61" stroke-width="0.85" stroke-linecap="round"/>
  <path d="{g['inner_arcs']}" fill="none" stroke="#F5F1E4" stroke-opacity="0.71" stroke-width="0.9" stroke-linecap="round"/>
  <path d="{g['outer_spokes']}" fill="none" stroke="#F5F1E4" stroke-opacity="0.91" stroke-width="1.05" stroke-linecap="round"/>
  <path d="{g['outer_arcs']}" fill="none" stroke="#FDFBF3" stroke-width="1.15" stroke-linecap="round"/>
  <path d="{g['outer_wisps']}" fill="none" stroke="#FBF8EE" stroke-opacity="0.78" stroke-width="0.85" stroke-linecap="round"/>
  <path d="{g['outer_dots']}" fill="#E5C478"/>
  <circle cx="{fmt(CX)}" cy="{fmt(CY)}" r="3.4" fill="url(#heart)"/>
  <path d="{seed_stems}" fill="none" stroke="#F5F0DF" stroke-opacity="0.92" stroke-width="1.0" stroke-linecap="round"/>
  <path d="{seed_plumes}" fill="none" stroke="#FDF8EC" stroke-width="1.05" stroke-linecap="round"/>
  <path d="{seed_bodies}" fill="#ECCA7B"/>
  <circle cx="60.5" cy="31.5" r="0.85" fill="#F7E5B4" opacity="0.77"/>
  <circle cx="74.8" cy="39.2" r="0.7" fill="#F7E5B4" opacity="0.60"/>
</svg>
"""


def generate_monochrome_svg(g: dict) -> str:
    seed_bodies = " ".join(s[0] for s in g["mono_seeds"])
    seed_stems = " ".join(s[1] for s in g["mono_seeds"])
    seed_plumes = " ".join(s[2] for s in g["mono_seeds"])
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" role="img" aria-labelledby="title">
  <title id="title">Dandelion Reader — monochrome mark</title>
  <path d="{g['mono_page_left']}" fill="#F0EEE4"/>
  <path d="{g['mono_page_right']}" fill="#F0EEE4"/>
  <path d="{g['mono_stem']}" fill="none" stroke="#F0EEE4" stroke-width="2.5" stroke-linecap="round"/>
  <path d="{g['mono_spokes']}" fill="none" stroke="#F0EEE4" stroke-width="1.45" stroke-linecap="round"/>
  <path d="{g['mono_arcs']}" fill="none" stroke="#F0EEE4" stroke-width="1.55" stroke-linecap="round"/>
  <circle cx="{fmt(CX)}" cy="{fmt(CY)}" r="3.6" fill="#F0EEE4"/>
  <path d="{seed_stems}" fill="none" stroke="#F0EEE4" stroke-width="1.35" stroke-linecap="round"/>
  <path d="{seed_plumes}" fill="none" stroke="#F0EEE4" stroke-width="1.45" stroke-linecap="round"/>
  <path d="{seed_bodies}" fill="#F0EEE4"/>
</svg>
"""


if __name__ == "__main__":
    g = build_geometry()
    brand = ROOT / "branding"
    brand.mkdir(exist_ok=True)
    drawables = ROOT / "app/src/main/res/drawable"
    drawables.mkdir(parents=True, exist_ok=True)

    (brand / "dandelion-reader.svg").write_text(generate_color_svg(g))
    (brand / "dandelion-reader-monochrome.svg").write_text(generate_monochrome_svg(g))
    desktop_res = ROOT / "desktop/src/main/resources"
    if desktop_res.exists():
        (desktop_res / "dandelion-reader.svg").write_text(generate_color_svg(g))
    (drawables / "ic_launcher_background.xml").write_text(generate_background_vector())
    (drawables / "dandelion_mark.xml").write_text(generate_foreground_vector(g))
    (drawables / "dandelion_monochrome.xml").write_text(generate_monochrome_vector(g))

    folder = ROOT / "app/src/main/res/mipmap-anydpi"
    folder.mkdir(parents=True, exist_ok=True)
    xml = (
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
        '    <foreground android:drawable="@drawable/dandelion_mark"/>\n'
        '    <monochrome android:drawable="@drawable/dandelion_monochrome"/>\n'
        "</adaptive-icon>\n"
    )
    for name in ["ic_launcher.xml", "ic_launcher_round.xml"]:
        (folder / name).write_text(xml)
