"""Two loopback sites, connected to a disposable Android emulator using adb reverse."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from time import sleep

class Page(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith('/slow'):
            sleep(25)
            self.send_response(204)
            self.end_headers()
            return
        if self.path == '/start':
            page = ('<title>source</title><a href="http://127.0.0.1:18762/landing">Pindah situs</a>'
                    + ''.join(f'<img src="/slow{i}">' for i in range(8)))
        elif self.path == '/landing':
            self.send_response(302)
            self.send_header('Location', '/destination')
            self.end_headers()
            return
        elif self.path == '/destination':
            page = """<title>destination</title>
              <button onclick="document.title='clicked'">Play</button>
              <div id="feed"></div>
              <script>document.getElementById('feed').innerHTML='<div><span>Item</span></div>'.repeat(3000)</script>"""
        else:
            self.send_error(404)
            return
        body = ("""<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0}a,button{display:block;width:100%;height:42vh}</style>
            <script>
            window.testDown=0; window.testClick=0;
            addEventListener('pointerdown',()=>window.testDown++,true);
            addEventListener('click',()=>window.testClick++,true);
            </script>""" + page).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Set-Cookie', 'test=1; Path=/; SameSite=Lax')
        self.end_headers()
        self.wfile.write(body)

for port in [18761, 18762]:
    Thread(target=ThreadingHTTPServer(('127.0.0.1', port), Page).serve_forever).start()
