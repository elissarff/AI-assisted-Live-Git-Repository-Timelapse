#!/bin/bash
set -euo pipefail
umask 077
exec 9>/run/lock/gitlapse-backup.lock
flock -w 120 9
backup_dir=/var/backups/gitlapse
state_dir=/var/lib/gitlapse-ops
mkdir -p "$backup_dir" "$state_dir"
backup="$backup_dir/gitlapse-$(date -u +%Y%m%dT%H%M%SZ).tar.age"
work=$(mktemp -d "$backup_dir/.backup.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
runuser -u postgres -- pg_dump -Fc git_timelapse > "$work/database.dump"
# Fail the backup if PostgreSQL cannot read the dump archive catalog.
pg_restore --list "$work/database.dump" > /dev/null
cp /etc/gitlapse/backend.env "$work/backend.env"
cp /etc/gitlapse/db-password "$work/db-password"
cp /opt/gitlapse/current/release.json "$work/release.json"
cp /etc/nginx/sites-available/gitlapse "$work/nginx.conf"
tar -C "$work" -cf - database.dump backend.env db-password release.json nginx.conf |
    age --encrypt -R /etc/gitlapse/backup-recipients.txt -o "$backup.tmp"
mv "$backup.tmp" "$backup"
sha256sum "$backup" > "$backup.sha256"
python3 - "$backup" "$state_dir/backup.json" <<'PY'
import json,os,sys,time
from pathlib import Path
out=Path(sys.argv[2]);tmp=out.with_suffix('.tmp')
previous={}
try:previous=json.loads(out.read_text())
except (OSError,ValueError):pass
tmp.write_text(json.dumps({'created_at':int(time.time()),'bytes':Path(sys.argv[1]).stat().st_size,'encrypted':True,'off_vm':False,
    'last_off_vm_at':previous.get('last_off_vm_at',0),'off_vm_destination':previous.get('off_vm_destination','')}))
os.chmod(tmp,0o600);tmp.replace(out)
PY
# Only prune completed encrypted archives after a successful new backup.
find "$backup_dir" -maxdepth 1 -type f -name 'gitlapse-*.tar.age*' -mtime +7 -delete
if [[ -x /usr/local/sbin/gitlapse-upload-backup && -f /etc/gitlapse/object-storage.json ]]; then
    /usr/local/sbin/gitlapse-upload-backup "$backup"
fi
