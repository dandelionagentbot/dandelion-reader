"""Authenticated Calibre-Web-Automated-shaped OPDS server for device verification; never used by production code.

Run: python3 tools/calibre_fixture_server.py --port 8765
Emulator address: http://10.0.2.2:8765/calibre (reader / test-password)
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse, unquote
import argparse
import base64
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/androidTest/assets'
NS = '{http://www.w3.org/2005/Atom}'
AUTH = 'Basic ' + base64.b64encode(b'reader:test-password').decode()

INDEX_WITH_SHELVES = """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <id>urn:uuid:2853dacf-ed79-42f5-8e8a-a7bb3d1ae6a2</id>
  <title>Calibre-Web-Automated</title>
  <link rel="self" href="/calibre/opds" type="application/atom+xml;profile=opds-catalog;kind=navigation"/>
  <link rel="search" href="/calibre/opds/osd" type="application/opensearchdescription+xml"/>
  <link type="application/atom+xml" rel="search" title="Search" href="/calibre/opds/search/{searchTerms}"/>
  <entry><title>Alphabetical Books</title><id>/calibre/opds/books</id><link href="/calibre/opds/books" type="application/atom+xml;profile=opds-catalog"/></entry>
  <entry><title>Shelves</title><id>/calibre/opds/shelfindex</id><link href="/calibre/opds/shelfindex" type="application/atom+xml;profile=opds-catalog"/></entry>
  <entry><title>Magic Shelves</title><id>/calibre/opds/magicshelfindex</id><link href="/calibre/opds/magicshelfindex" type="application/atom+xml;profile=opds-catalog"/></entry>
  <entry><title>Authors</title><id>/calibre/opds/author</id><link href="/calibre/opds/author" type="application/atom+xml;profile=opds-catalog"/></entry>
  <entry><title>Recently added</title><link href="/calibre/opds/new" type="application/atom+xml;profile=opds-catalog"/></entry>
</feed>
""".encode()

SHELF_INDEX_XML = """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <id>urn:uuid:shelfindex</id>
  <title>Shelves</title>
  <entry>
    <title>Field Research</title>
    <id>/calibre/opds/shelf/1</id>
    <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/1"/>
  </entry>
  <entry>
    <title>Travel &amp; Maps (Public)</title>
    <id>/calibre/opds/shelf/2</id>
    <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/2"/>
  </entry>
</feed>
""".encode()

MAGIC_SHELF_INDEX_XML = """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <id>urn:uuid:magicshelfindex</id>
  <title>Magic Shelves</title>
  <entry>
    <title>Nature Picks (Magic)</title>
    <id>/calibre/opds/magicshelf/1</id>
    <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/magicshelf/1"/>
  </entry>
</feed>
""".encode()


def build_shelf_feed(titles: set[str], pdf_size: int) -> bytes:
    entries_xml = []
    for asset_name in ('books.xml', 'books-next.xml'):
        raw = (ASSETS / asset_name).read_text().replace('length="12345"', f'length="{pdf_size}"')
        root = ET.fromstring(raw)
        for elem in list(root):
            if elem.tag == NS + 'entry':
                title_el = elem.find(NS + 'title')
                if title_el is not None and (title_el.text or '').strip() in titles:
                    entries_xml.append(ET.tostring(elem, encoding='unicode'))
    body = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<feed xmlns="http://www.w3.org/2005/Atom">\n'
        '  <id>urn:uuid:shelf-feed</id><title>Shelf</title>\n'
        + '\n'.join(entries_xml)
        + '\n</feed>\n'
    )
    return body.encode('utf-8')


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.headers.get('Authorization') != AUTH:
            self.send_response(401); self.send_header('WWW-Authenticate', 'Basic realm="Calibre-Web"'); self.end_headers(); return
        route = urlparse(self.path)
        pdf_size = (ASSETS / "field-notes.pdf").stat().st_size
        if route.path in ('/calibre/opds', '/calibre/opds/'):
            self.reply(INDEX_WITH_SHELVES, 'application/atom+xml'); return
        if route.path in ('/calibre/opds/shelfindex', '/calibre/opds/shelfindex/'):
            self.reply(SHELF_INDEX_XML, 'application/atom+xml'); return
        if route.path in ('/calibre/opds/magicshelfindex', '/calibre/opds/magicshelfindex/'):
            self.reply(MAGIC_SHELF_INDEX_XML, 'application/atom+xml'); return
        if route.path in ('/calibre/opds/shelf/1', '/calibre/opds/shelf/1/'):
            self.reply(build_shelf_feed({'Field Notes'}, pdf_size), 'application/atom+xml'); return
        if route.path in ('/calibre/opds/shelf/2', '/calibre/opds/shelf/2/'):
            self.reply(build_shelf_feed({'The Quiet Atlas'}, pdf_size), 'application/atom+xml'); return
        if route.path in ('/calibre/opds/magicshelf/1', '/calibre/opds/magicshelf/1/'):
            self.reply(build_shelf_feed({'Field Notes', 'Wild Gardens'}, pdf_size), 'application/atom+xml'); return
        routes = {'/calibre/opds/books':'alphabetical.xml',
                  '/calibre/opds/books/letter/00':'books-next.xml' if route.query else 'books.xml'}
        file = routes.get(route.path)
        if file:
            data = (ASSETS / file).read_bytes().replace(b'length="12345"', f'length="{pdf_size}"'.encode())
            self.reply(data, 'application/atom+xml'); return
        if route.path.startswith('/calibre/opds/search/'):
            query = unquote(route.path.split('/search/',1)[1]).casefold()
            root = ET.fromstring((ASSETS/'books.xml').read_text())
            for element in list(root):
                if element.tag == NS+'link' or element.tag == NS+'entry' and query not in ' '.join(element.itertext()).casefold(): root.remove(element)
            self.reply(ET.tostring(root, encoding='utf-8'), 'application/atom+xml'); return
        if route.path.startswith('/calibre/opds/cover/'):
            file = ASSETS / f'cover-{route.path.rsplit("/",1)[1]}.jpg'
            if file.is_file(): self.reply(file.read_bytes(), 'image/jpeg'); return
        if route.path in ['/calibre/opds/download/1/pdf','/calibre/opds/download/3/pdf']:
            self.reply((ASSETS/'field-notes.pdf').read_bytes(), 'application/pdf'); return
        self.send_response(404); self.end_headers()
    def reply(self, data, mime):
        self.send_response(200); self.send_header('Content-Type', mime); self.send_header('Content-Length', str(len(data))); self.end_headers(); self.wfile.write(data)
    def log_message(self, fmt, *args):
        print(f'{self.command} {urlparse(self.path).path} {args[1] if len(args)>1 else ""}', flush=True)

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('--port', type=int, default=8765); args = parser.parse_args()
    print(f'Local OPDS fixture on port {args.port}; test credentials: reader / test-password', flush=True)
    ThreadingHTTPServer(('0.0.0.0', args.port), Handler).serve_forever()
