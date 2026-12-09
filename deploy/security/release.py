#!/usr/bin/python3 -I
"""Root-owned, fixed-function installer. CI source is never executed as root."""
import fcntl
import io
import json
import os
from pathlib import Path, PurePosixPath
import pwd
import re
import shutil
import signal
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request

ROOT = Path('/opt/gitlapse/releases')
STATE = Path('/var/lib/gitlapse-ci')
BUILD_USER = 'gitlapse-build'
REPO = 'https://github.com/elissarff/AI-assisted-Live-Git-Repository-Timelapse'
MAX_SOURCE = 50 * 1024 * 1024
MAX_ARTIFACT = 512 * 1024 * 1024


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def validate_member(member):
    path = PurePosixPath(member.name)
    if path.is_absolute() or '..' in path.parts or not member.isfile() or member.size > MAX_SOURCE:
        raise ValueError('Only bounded regular source files are accepted')
    allowed = member.name == 'manifest.json' or member.name == 'backend/pom.xml' or member.name.startswith('backend/src/') or member.name.startswith('frontend/')
    if not allowed or any(p in ('.git', 'node_modules', 'dist', 'target') or p.startswith('.env') for p in path.parts):
        raise ValueError('Unexpected source path')
    return path


def extract_source(archive, destination):
    total = 0
    seen = set()
    with tarfile.open(archive, mode='r:') as tar:
        for index, member in enumerate(tar):
            path = validate_member(member)
            total += member.size
            if index >= 10000 or total > MAX_SOURCE or member.name in seen:
                raise ValueError('Source archive exceeds limits or repeats paths')
            seen.add(member.name)
            target = destination.joinpath(*path.parts)
            target.parent.mkdir(parents=True, exist_ok=True)
            with tar.extractfile(member) as source, target.open('xb') as out:
                shutil.copyfileobj(source, out)
    return json.loads((destination / 'manifest.json').read_text())


def safe_open(source):
    # Check every ancestor using directory FDs; checking only the final filename
    # would still permit a build to swap a parent directory for a symlink.
    parts = Path(source).absolute().parts
    parent = os.open('/', os.O_RDONLY | os.O_DIRECTORY)
    try:
        for component in parts[1:-1]:
            child = os.open(component, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
            os.close(parent)
            parent = child
        return os.open(parts[-1], os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
    finally:
        os.close(parent)


def install_file(source, destination, limit=MAX_ARTIFACT):
    # A build can create symlinks; root must never follow them when installing artifacts.
    fd = safe_open(source)
    with os.fdopen(fd, 'rb') as inp:
        info = os.fstat(inp.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size > limit:
            raise ValueError('Invalid build artifact')
        with destination.open('xb') as out:
            remaining = limit + 1
            while remaining:
                block = inp.read(min(1024 * 1024, remaining))
                if not block:
                    break
                out.write(block)
                remaining -= len(block)
            if remaining == 0:
                raise ValueError('Build artifact exceeds limit')
    destination.chmod(0o644)


def build(command, directory, unit):
    run('/usr/bin/systemd-run', '--wait', '--pipe', '--collect', '--quiet', '--service-type=exec',
        '--unit=' + unit, '--uid=' + BUILD_USER, '--gid=' + BUILD_USER,
        '--working-directory=' + str(directory), '--setenv=HOME=/var/lib/gitlapse-build',
        '--setenv=VITE_API_BASE_URL=', '--setenv=PATH=/usr/local/bin:/usr/bin:/bin',
        '--property=NoNewPrivileges=yes', '--property=PrivateTmp=yes',
        '--property=ProtectSystem=strict', '--property=ProtectHome=yes',
        '--property=ReadWritePaths=/var/lib/gitlapse-build',
        '--property=MemoryMax=4G', '--property=TasksMax=256', '--property=CPUQuota=180%',
        '--property=RuntimeMaxSec=1200', *command, timeout=1250)


def switch_release(release):
    temporary = Path('/opt/gitlapse/.current-next')
    temporary.unlink(missing_ok=True)
    temporary.symlink_to(release)
    temporary.replace('/opt/gitlapse/current')


def main():
    if os.geteuid() != 0 or len(sys.argv) != 1:
        raise RuntimeError('Fixed installer must run through the configured sudo rule')
    STATE.mkdir(mode=0o700, exist_ok=True)
    with (STATE / 'release.lock').open('w') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if shutil.disk_usage('/').free < 3 * 1024**3:
            raise RuntimeError('Not enough free space for a release')
        signal.alarm(180)
        with tempfile.TemporaryDirectory(dir=STATE) as incoming:
            archive = Path(incoming) / 'source.tar'
            with archive.open('xb') as out:
                size = 0
                while True:
                    chunk = sys.stdin.buffer.read(1024 * 1024)
                    if not chunk:
                        break
                    size += len(chunk)
                    if size > MAX_SOURCE + 10 * 1024 * 1024:
                        raise ValueError('Upload exceeds size limit')
                    out.write(chunk)
            signal.alarm(0)
            staging = Path(incoming) / 'source'
            staging.mkdir()
            manifest = extract_source(archive, staging)
            release_id = manifest['release_id']
            if not re.fullmatch(r'gha-[0-9]+-[0-9]+-[0-9a-f]{12}', release_id):
                raise ValueError('Invalid release ID')
            if manifest.get('source_branch') != 'deploy' or not re.fullmatch(r'[0-9a-f]{40}', manifest['source_commit']):
                raise ValueError('Only a deploy commit is accepted')
            if not re.fullmatch(re.escape(REPO) + r'/actions/runs/[0-9]+', manifest['workflow_run_url']):
                raise ValueError('Invalid workflow URL')
            work = Path('/var/lib/gitlapse-build') / release_id
            if work.exists():
                raise ValueError('Release ID already exists')
            shutil.move(staging, work)
        account = pwd.getpwnam(BUILD_USER)
        for directory, dirs, files in os.walk(work):
            os.chown(directory, account.pw_uid, account.pw_gid)
            for name in files:
                os.chown(Path(directory) / name, account.pw_uid, account.pw_gid)
        try:
            build(['/usr/local/bin/npm', 'ci'], work / 'frontend', release_id + '-npm')
            build(['/usr/local/bin/npm', 'run', 'build'], work / 'frontend', release_id + '-frontend')
            if (work / 'frontend/tests/categorizationRun.test.mjs').is_file():
                build(['/usr/local/bin/npm', 'run', 'test:categorization'], work / 'frontend', release_id + '-frontend-tests')
            if (work / 'frontend/tests/repositoryLive.test.mjs').is_file():
                build(['/usr/local/bin/npm', 'run', 'test:live'], work / 'frontend', release_id + '-live-tests')
            build(['/usr/bin/mvn', '-B', '-ntp', 'clean', 'verify'], work / 'backend', release_id + '-backend')
            release = ROOT / release_id
            release.mkdir(mode=0o755)
            install_file(work / 'backend/target/backend-0.0.1-SNAPSHOT.jar', release / 'backend.jar')
            frontend = work / 'frontend/dist'
            if frontend.is_symlink() or not frontend.is_dir():
                raise ValueError('Invalid frontend output')
            total = 0
            for directory, dirs, files in os.walk(frontend, followlinks=False):
                for name in dirs:
                    if (Path(directory) / name).is_symlink():
                        raise ValueError('Symlink in frontend output')
                relative = Path(directory).relative_to(frontend)
                target = release / 'frontend' / relative
                target.mkdir(parents=True, exist_ok=True, mode=0o755)
                for name in files:
                    src = Path(directory) / name
                    total += src.lstat().st_size
                    if total > MAX_SOURCE:
                        raise ValueError('Frontend output too large')
                    # Each ancestor was checked above; only the unprivileged build account
                    # can alter source. Destination paths are newly created and root-owned.
                    install_file(src, target / name, MAX_SOURCE)
            manifest['deployed_at'] = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
            (release / 'release.json').write_text(json.dumps(manifest, indent=2) + '\n')
            run('/usr/local/sbin/gitlapse-backup')
            previous = Path('/opt/gitlapse/current').resolve()
            try:
                switch_release(release)
                run('/usr/bin/systemctl', 'restart', 'gitlapse')
                for attempt in range(40):
                    try:
                        with urllib.request.urlopen('http://127.0.0.1:8080/health', timeout=3) as response:
                            if response.status == 200:
                                break
                    except Exception:
                        time.sleep(3)
                else:
                    raise RuntimeError('Backend health check failed')
                run('/usr/bin/curl', '--fail', '--silent', '--show-error', '--max-time', '15',
                    '--resolve', 'gitlapse.dev:443:127.0.0.1', 'https://gitlapse.dev/', stdout=subprocess.DEVNULL)
            except Exception:
                switch_release(previous)
                run('/usr/bin/systemctl', 'restart', 'gitlapse')
                raise
            print('Activated release ' + release_id, flush=True)
        finally:
            # Build data is expendable; repository clones, DB, and credentials live elsewhere.
            shutil.rmtree(work, ignore_errors=True)


if __name__ == '__main__':
    main()
