"""Test-only proxy. Drop the first POST reply only after Rails has returned 201."""
import http.client
import json
from http.server import BaseHTTPRequestHandler, HTTPServer

class Proxy(BaseHTTPRequestHandler):
    def forward(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        conn = http.client.HTTPConnection("ledger", 3000, timeout=4)
        try:
            conn.request(self.command, self.path, body, {"Content-Type": "application/json"})
            res = conn.getresponse()
            reply = res.read()
            drop = self.command == "POST" and res.status == 201 and not self.server.dropped
            print(json.dumps(dict(method=self.command, path=self.path, status=res.status,
                                  receipt=json.loads(reply), dropped=drop)), flush=True)
            if drop:
                self.server.dropped = True
                self.close_connection = True
                return
            self.send_response(res.status)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(reply)
        finally:
            conn.close()
    do_GET = forward
    do_POST = forward

server = HTTPServer(("",8000),Proxy)
server.dropped = False
server.serve_forever()
