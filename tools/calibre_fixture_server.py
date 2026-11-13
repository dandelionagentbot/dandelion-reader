"""Authenticated Calibre-Web-shaped OPDS server for device verification; never used by production code.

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

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.headers.get('Authorization') != AUTH:
            self.send_response(401); self.send_header('WWW-Authenticate', 'Basic realm="Calibre-Web"'); self.end_headers(); return
        route = urlparse(self.path)
        routes = {'/calibre/opds':'index.xml','/calibre/opds/':'index.xml','/calibre/opds/books':'alphabetical.xml',
                  '/calibre/opds/books/letter/00':'books-next.xml' if route.query else 'books.xml'}
        file = routes.get(route.path)
        if file:
            data = (ASSETS / file).read_bytes().replace(b'length="12345"', f'length="{(ASSETS/"field-notes.pdf").stat().st_size}"'.encode())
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
