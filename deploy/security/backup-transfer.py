#!/usr/bin/python3 -I
"""Exports ciphertext only; confirmation is accepted only for a matching archive digest."""
import fcntl,hashlib,json,os
from pathlib import Path
import sys,time

BACKUPS=Path('/var/backups/gitlapse')
STATE=Path('/var/lib/gitlapse-ops')

def main():
    if os.geteuid()!=0 or len(sys.argv)!=2: raise SystemExit(64)
    lock=open('/run/lock/gitlapse-backup.lock','a')
    fcntl.flock(lock,fcntl.LOCK_EX)
    if sys.argv[1]=='export':
        backups=sorted(BACKUPS.glob('gitlapse-*.tar.age'))
        if not backups: raise RuntimeError('No encrypted backup')
        latest=backups[-1]
        if latest.stat().st_size>10*1024*1024: raise RuntimeError('Free backup upload limit exceeded; operator action required')
        if time.time()-latest.stat().st_mtime>26*3600: raise RuntimeError('Encrypted backup is stale')
        with latest.open('rb') as archive:
            while block:=archive.read(1024*1024): sys.stdout.buffer.write(block)
    elif sys.argv[1]=='confirm':
        request=json.loads(sys.stdin.buffer.read(1024))
        digest=request.get('sha256','')
        if len(digest)!=64 or any(c not in '0123456789abcdef' for c in digest): raise ValueError('Invalid digest')
        matched=None
        for backup in sorted(BACKUPS.glob('gitlapse-*.tar.age'),reverse=True):
            if hashlib.sha256(backup.read_bytes()).hexdigest()==digest:
                matched=backup;break
        if matched is None: raise ValueError('No matching encrypted backup')
        status=json.loads((STATE/'backup.json').read_text())
        # Do not mark a newer backup as exported if CI uploaded an older archive.
        latest=sorted(BACKUPS.glob('gitlapse-*.tar.age'))[-1]
        if latest==matched:
            status.update(off_vm=True,off_vm_at=int(time.time()),last_off_vm_at=int(matched.stat().st_mtime),off_vm_destination='GitHub encrypted artifact')
            temp=STATE/'backup-confirm.tmp';temp.write_text(json.dumps(status));temp.chmod(0o600);temp.replace(STATE/'backup.json')
        print('Confirmed off-VM encrypted backup')
    else: raise SystemExit(64)
if __name__=='__main__':main()
