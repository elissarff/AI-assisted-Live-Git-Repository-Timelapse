#!/usr/bin/python3 -I
"""Local-only operator dashboard; open through an SSH tunnel, never public Nginx."""
from http.server import BaseHTTPRequestHandler,HTTPServer
import json
from pathlib import Path

HTML='''<!doctype html><html lang="en"><meta charset="utf-8"><title>GitLapse developer health</title>
<style>body{font:16px system-ui;max-width:900px;margin:40px auto;padding:0 20px;background:#111827;color:#e5e7eb}pre{white-space:pre-wrap;background:#1f2937;padding:20px;border-radius:10px}button{padding:8px 16px}</style>
<h1>GitLapse developer health</h1><p>Local operator view · refreshes every 30 seconds</p><pre id="status">Loading…</pre>
<script src="/dashboard.js"></script></html>'''
JS="""async function refresh(){try{const s=await(await fetch('/status.json')).json();document.getElementById('status').textContent=JSON.stringify(s,null,2)}catch{document.getElementById('status').textContent='Monitor unavailable'}}refresh();setInterval(refresh,30000);"""
class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path=='/': data=HTML.encode();kind='text/html; charset=utf-8'
        elif self.path=='/dashboard.js': data=JS.encode();kind='text/javascript'
        elif self.path=='/status.json':
            try: data=Path('/var/lib/gitlapse-ops/status.json').read_bytes()
            except OSError: self.send_error(503);return
            kind='application/json'
        else: self.send_error(404);return
        self.send_response(200);self.send_header('Content-Type',kind);self.send_header('Cache-Control','no-store')
        self.send_header('X-Content-Type-Options','nosniff');self.send_header('Content-Security-Policy',"default-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'")
        self.end_headers();self.wfile.write(data)
    def log_message(self,*args): pass
if __name__=='__main__': HTTPServer(('127.0.0.1',9091),Handler).serve_forever()
