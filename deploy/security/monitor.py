#!/usr/bin/python3 -I
"""No secrets or repository contents in this status document. Runs outside the JVM."""
import json
from pathlib import Path
import shutil
import subprocess
import time
import urllib.request

STATE=Path('/var/lib/gitlapse-ops')

def command(*args):
    return subprocess.run(args, capture_output=True, text=True, timeout=15)


def collect():
    alerts=[]
    services={name:command('/usr/bin/systemctl','is-active',name).stdout.strip()
              for name in ['gitlapse','nginx','postgresql']}
    for name,status in services.items():
        if status != 'active': alerts.append(name+' service is not active')
    try:
        with urllib.request.urlopen('http://127.0.0.1:8080/health',timeout=5) as response:
            healthy=response.status==200
    except Exception: healthy=False
    if not healthy: alerts.append('Backend health check failed')
    disk=shutil.disk_usage('/')
    used_percent=round(100*disk.used/disk.total,1)
    if used_percent>=80: alerts.append('Disk usage is at least 80%')
    if disk.free<2*1024**3: alerts.append('Free disk space is below 2 GiB')
    backup={}
    try: backup=json.loads((STATE/'backup.json').read_text())
    except (OSError,ValueError): pass
    if time.time()-backup.get('created_at',0)>26*3600: alerts.append('No recent successful encrypted backup')
    if time.time()-backup.get('last_off_vm_at',0)>26*3600: alerts.append('No confirmed off-VM backup within 26 hours')
    result=command('/usr/bin/openssl','x509','-checkend','1209600','-noout','-in','/etc/letsencrypt/live/gitlapse.dev/fullchain.pem')
    if result.returncode: alerts.append('TLS certificate expires within 14 days or cannot be read')
    ssh=command('/usr/bin/journalctl','-u','ssh','--since','15 minutes ago','--no-pager','-o','cat').stdout
    failed=sum('Failed publickey' in line or 'Failed password' in line or 'Invalid user' in line for line in ssh.splitlines())
    if failed>=20: alerts.append('At least 20 failed SSH authentication attempts in 15 minutes')
    now=int(time.time())
    return {'checked_at':now,'healthy':not alerts,'backend_healthy':healthy,'services':services,
            'disk':{'used_percent':used_percent,'free_bytes':disk.free},'backup':backup,
            'certificate_valid_for_14_days':result.returncode==0,'failed_ssh_15_minutes':failed,'alerts':alerts}


def main():
    STATE.mkdir(mode=0o700,exist_ok=True)
    status=collect()
    previous={}
    try: previous=json.loads((STATE/'status.json').read_text())
    except (OSError,ValueError): pass
    tmp=STATE/'status.tmp'
    tmp.write_text(json.dumps(status,indent=2)+'\n');tmp.chmod(0o600);tmp.replace(STATE/'status.json')
    public=Path('/var/www/gitlapse/ops-health.json')
    public_tmp=public.with_suffix('.tmp')
    public_tmp.write_text(json.dumps({'healthy':status['healthy'],'checked_at':status['checked_at'],'alert_count':len(status['alerts'])}))
    public_tmp.chmod(0o644);public_tmp.replace(public)
    if previous.get('alerts')!=status['alerts']:
        with (STATE/'events.jsonl').open('a') as events:
            events.write(json.dumps({'time':status['checked_at'],'alerts':status['alerts']})+'\n')
        print('GitLapse monitor: '+('; '.join(status['alerts']) or 'all checks healthy'))


if __name__=='__main__': main()
