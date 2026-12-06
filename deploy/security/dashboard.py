#!/usr/bin/python3 -I
"""Loopback operator dashboard; exposed only through authenticated HTTPS or an SSH tunnel."""
from http.server import BaseHTTPRequestHandler,HTTPServer
import json
from pathlib import Path

HTML='''<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>GitLapse developer health</title>
<style>body{font:16px system-ui;max-width:1000px;margin:40px auto;padding:0 24px;background:#111827;color:#e5e7eb}h1{margin-bottom:8px}p{color:#b6c2d3}.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:16px;margin:28px 0}.card,pre,.alerts{background:#1f2937;padding:20px;border-radius:12px}.card small{display:block;color:#b6c2d3;margin-bottom:10px}.card strong{font-size:22px}pre{white-space:pre-wrap;font-size:13px}.good{color:#86efac}.warning{color:#fcd34d}.alerts{line-height:1.7}summary{cursor:pointer;margin:24px 0}footer{font-size:13px;color:#b6c2d3;margin-top:28px}</style>
<h1>GitLapse developer health</h1><p>Private operator view · checked outside the app · refreshes every 30 seconds</p>
<h2 id="overall">Checking status…</h2><p id="updated"></p>
<div class="cards"><div class="card"><small>Application</small><strong id="backend">—</strong></div><div class="card"><small>Disk space available</small><strong id="disk">—</strong></div><div class="card"><small>Latest encrypted backup</small><strong id="backup">—</strong></div><div class="card"><small>Confirmed off-VM backup</small><strong id="external">—</strong></div><div class="card"><small>HTTPS certificate</small><strong id="certificate">—</strong></div><div class="card"><small>Failed SSH attempts / 15 min</small><strong id="ssh">—</strong></div></div>
<div class="alerts"><strong>Alerts</strong><ul id="alerts"></ul></div>
<details><summary>Technical details</summary><pre id="status">Loading…</pre></details>
<footer>Outage checks run from GitHub every 15 minutes. Failed checks use your GitHub inbox and email settings. Scheduled checks can be delayed. This page stays available if the backend stops, but requires a reachable VM. Developer access is separate from normal app access.</footer>
<script src="./dashboard.js"></script></html>'''
JS="""const text=(id,value)=>document.getElementById(id).textContent=value;
function age(time){if(!time)return 'Not confirmed';const minutes=Math.max(0,Math.floor((Date.now()/1000-time)/60));return minutes<60?minutes+' min ago':Math.floor(minutes/60)+' hours ago'}
async function refresh(){try{const response=await fetch('./status.json');if(!response.ok)throw Error('Monitor unavailable');const s=await response.json();const old=Date.now()/1000-s.checked_at>600;const good=s.healthy&&!old;const overall=document.getElementById('overall');overall.textContent=good?'All checks healthy':'Needs attention';overall.className=good?'good':'warning';text('updated','Last checked '+new Date(s.checked_at*1000).toLocaleString());text('backend',s.backend_healthy?'Running':'Unavailable');text('disk',(s.disk.free_bytes/1073741824).toFixed(1)+' GiB free');text('backup',age(s.backup.created_at));text('external',age(s.backup.last_off_vm_at));text('certificate',s.certificate_valid_for_14_days?'Valid beyond 14 days':'Check renewal');text('ssh',String(s.failed_ssh_15_minutes));const list=document.getElementById('alerts');list.replaceChildren();const alerts=[...s.alerts];if(old)alerts.push('Monitor status is older than 10 minutes');for(const alert of alerts.length?alerts:['No active alerts']){const item=document.createElement('li');item.textContent=alert;list.append(item)}text('status',JSON.stringify(s,null,2))}catch{text('overall','Monitor unavailable');document.getElementById('overall').className='warning'}}refresh();setInterval(refresh,30000);"""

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
