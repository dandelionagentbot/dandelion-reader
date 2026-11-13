"""Reproduce the original, editable Dandelion identity and Android vectors. No external assets."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# Each stroke is original geometry in the adaptive icon's 108-unit coordinate space.
STROKES = [
    ("#C8D9C1", "M54 78 C46 72 37 69 27 70 L27 54 C38 53 47 57 54 63 C61 57 70 53 81 54 L81 70 C71 69 62 72 54 78 Z", "none", 2.4),
    ("#C8D9C1", "M54 64 L54 77 M32 60 C39 60 45 62 49 65 M59 65 C64 62 70 60 76 60", "none", 1.8),
    ("#D7C79E", "M54 62 C54 54 57 49 55 42", "none", 2.1),
    ("#F0EEE4", "M54 41 L54 28 M54 38 L44 31 M54 38 L64 31 M54 38 L42 39 M54 38 L65 40 M54 38 L47 46 M54 38 L62 46", "none", 1.8),
    ("#F0EEE4", "M51 26 L54 28 L57 26 M41 29 L44 31 L44 27 M64 27 L64 31 L68 30 M39 36 L42 39 L39 42 M67 37 L65 40 L68 43 M44 46 L47 46 L47 49 M62 49 L62 46 L65 46", "none", 1.8),
    ("#D7C79E", "M70 36 L74 31 M71 29 L74 31 L77 32", "none", 1.8),
]

def svg(monochrome=False):
    paths = "\n".join(f'  <path d="{d}" fill="{fill}" stroke="{("#F0EEE4" if monochrome else color)}" stroke-width="{width}" stroke-linecap="round" stroke-linejoin="round"/>' for color,d,fill,width in STROKES)
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" role="img" aria-labelledby="title">\n  <title id="title">Dandelion Reader — pages taking flight</title>\n{paths}\n</svg>\n'

def vector(monochrome=False):
    paths = "\n".join(f'    <path android:pathData="{d}" android:fillColor="#00000000" android:strokeColor="{("#FFFFFF" if monochrome else color)}" android:strokeWidth="{width}" android:strokeLineCap="round" android:strokeLineJoin="round"/>' for color,d,fill,width in STROKES)
    return f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n{paths}\n</vector>\n'

if __name__ == '__main__':
    brand = ROOT / 'branding'; brand.mkdir(exist_ok=True)
    drawables = ROOT / 'app/src/main/res/drawable'; drawables.mkdir(parents=True, exist_ok=True)
    for mono, suffix in [(False, ''), (True, '-monochrome')]:
        (brand / f'dandelion-reader{suffix}.svg').write_text(svg(mono))
        (drawables / ('dandelion_monochrome.xml' if mono else 'dandelion_mark.xml')).write_text(vector(mono))
    for version in [26, 33]:
        folder = ROOT / f'app/src/main/res/mipmap-anydpi-v{version}'; folder.mkdir(parents=True, exist_ok=True)
        xml = '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n    <background android:drawable="@color/icon_background"/>\n    <foreground android:drawable="@drawable/dandelion_mark"/>\n'
        if version == 33: xml += '    <monochrome android:drawable="@drawable/dandelion_monochrome"/>\n'
        xml += '</adaptive-icon>\n'
        for name in ['ic_launcher.xml', 'ic_launcher_round.xml']: (folder / name).write_text(xml)
