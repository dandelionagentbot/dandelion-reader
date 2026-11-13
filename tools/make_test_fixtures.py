"""Generate original local fixtures. These files only enter test APKs, never the reader APK."""
from pathlib import Path
from reportlab.pdfgen import canvas
from reportlab.lib.colors import HexColor
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
TEST = ROOT / 'app/src/test/resources/fixtures'
DEVICE = ROOT / 'app/src/androidTest/assets'

def pdf(path, count):
    c = canvas.Canvas(str(path), pagesize=(600, 840), pageCompression=1)
    c.setTitle('Field Notes'); c.setAuthor('Émilie Laurent')
    for page in range(count):
        w, h = (840, 600) if page % 7 == 5 else (600, 840)
        c.setPageSize((w, h)); c.setFillColor(HexColor('#f5f0e5')); c.rect(0, 0, w, h, fill=1, stroke=0)
        c.setFillColor(HexColor('#677c68')); c.setFont('Helvetica', 11); c.drawString(54, h-64, 'D A N D E L I O N   /   F I E L D   N O T E S')
        c.setFillColor(HexColor('#25352d')); c.setFont('Times-Roman', 42); c.drawString(54, h-144, f'Chapter {page + 1}')
        c.setFont('Times-Roman', 17)
        lines = ['A quiet place to begin.', '', 'A seed travels lightly, carried by the air.',
                 'Between the pages, a new landscape takes shape.', 'Look closely. There is always something to discover.',
                 '', 'The books we keep become places we return to.']
        for index, text in enumerate(lines * 2): c.drawString(54, h-210-index*24, text)
        c.setFont('Helvetica', 11); c.drawCentredString(w/2, 32, str(page+1)); c.showPage()
    c.save()

def covers(directory):
    font = '/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf'
    palettes = [('#b6b391','#34493d'),('#415c64','#e3d9b8'),('#c28e6a','#3c3436'),('#908fa7','#252d39'),('#d3c9a8','#4f665c'),('#8eaaa1','#253d36')]
    titles = ['FIELD\nNOTES', 'THE QUIET\nATLAS', 'WILD\nGARDENS', 'NIGHT\nSWIMMING', 'A SMALL\nHISTORY', 'WAYS OF\nSEEING']
    for i, ((bg, ink), title) in enumerate(zip(palettes, titles)):
        im = Image.new('RGB', (400, 600), bg); d = ImageDraw.Draw(im)
        d.rectangle((24,24,376,576), outline=ink, width=1)
        d.text((42,55), 'DANDELION EDITIONS', font=ImageFont.truetype(font, 15), fill=ink)
        d.multiline_text((40,135), title, font=ImageFont.truetype(font, 43), fill=ink, spacing=12)
        for n in range(4):
            x=70+n*75; d.arc((x-45,350+n*8,x+75,520+n*8), 195, 350, fill=ink, width=2)
        d.text((42,545), ['ÉMILIE LAURENT','M. NORTH','J. WILDER'][i%3], font=ImageFont.truetype(font, 17), fill=ink)
        im.save(directory / f'cover-{i+1}.jpg', quality=88)

if __name__ == '__main__':
    TEST.mkdir(parents=True, exist_ok=True); DEVICE.mkdir(parents=True, exist_ok=True)
    pdf(DEVICE/'field-notes.pdf', 24)
    pdf(DEVICE/'thousand-pages.pdf', 1000)
    covers(DEVICE)
    (TEST/'valid.pdf').write_bytes((DEVICE/'field-notes.pdf').read_bytes())
