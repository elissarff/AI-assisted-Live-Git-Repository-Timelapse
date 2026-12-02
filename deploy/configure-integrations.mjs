#!/usr/bin/env node
import {readFileSync} from 'node:fs';
import {parseArgs, parseEnv} from 'node:util';
import {spawnSync} from 'node:child_process';
import {createPrivateKey, sign} from 'node:crypto';

const {values: options} = parseArgs({options: {
  'env-file': {type: 'string'}, 'with-github': {type: 'boolean'}, check: {type: 'boolean'},
}});
const remote = String.raw`
import json, os, re, shlex, shutil, subprocess, tempfile, time, urllib.request
from pathlib import Path
settings = json.load(__import__('sys').stdin)
if not all(re.fullmatch(r'(GITHUB|GEMINI|AI)_[A-Z0-9_]+', k) and isinstance(v, str) for k, v in settings.items()):
    raise SystemExit('Unexpected integration setting')
if settings.get('GITHUB_APP_PRIVATE_KEY'):
    gate = subprocess.check_output(['curl', '--silent', '--show-error', '--max-time', '15', '--output', '/dev/null', '--write-out', '%{http_code}', 'https://gitlapse.dev/'], text=True).strip()
    if gate != '401':
        raise SystemExit('Private preview password protection must be active before installing the GitHub App key.')
path = Path('/etc/gitlapse/backend.env')
backup = Path('/etc/gitlapse/backend.env.before-integrations')
original = path.read_text()
values = dict(token.split('=', 1) for token in shlex.split(original, comments=True) if '=' in token)
values.update(settings)
def quote(value):
    return chr(34) + value.replace(chr(92), chr(92) * 2).replace(chr(34), chr(92) + chr(34)) + chr(34)
content = ''.join(k + '=' + quote(v) + chr(10) for k, v in values.items())
shutil.copy2(path, backup)
os.chmod(backup, 0o600)
fd, temporary = tempfile.mkstemp(prefix='.backend-env-', dir=str(path.parent))
try:
    with os.fdopen(fd, 'w') as output:
        os.fchmod(output.fileno(), 0o600)
        output.write(content)
        output.flush()
        os.fsync(output.fileno())
    os.replace(temporary, path)
finally:
    if os.path.exists(temporary): os.unlink(temporary)
try:
    subprocess.run(['systemctl', 'restart', 'gitlapse'], check=True)
    for attempt in range(40):
        try:
            with urllib.request.urlopen('http://127.0.0.1:8080/health', timeout=3) as response:
                if response.status == 200: break
        except Exception:
            time.sleep(2)
    else:
        raise RuntimeError('Backend failed health verification')
    pid = subprocess.check_output(['systemctl', 'show', '-p', 'MainPID', '--value', 'gitlapse'], text=True).strip()
    loaded = dict(item.split(b'=', 1) for item in Path('/proc/' + pid + '/environ').read_bytes().split(bytes([0])) if b'=' in item)
    if any(loaded.get(key.encode()) != value.encode() for key, value in settings.items()):
        raise RuntimeError('Integration environment did not load exactly')
except Exception:
    shutil.copy2(backup, path)
    subprocess.run(['systemctl', 'restart', 'gitlapse'], check=True)
    raise SystemExit('Configuration verification failed; previous environment restored.')
print('Backend healthy. Integration values loaded exactly; database and runtime settings preserved.')
for key in sorted(settings): print(key + ': configured')
`;
const shellQuote = value => "'" + value.replaceAll("'", "'\"'\"'") + "'";
if (options.check) {
  const compiled = spawnSync('python3', ['-c', 'import sys; compile(sys.stdin.read(), "integration-config", "exec")'], {input: remote, encoding: 'utf8'});
  const quoted = spawnSync('sh', ['-c', 'printf %s ' + shellQuote(remote)], {encoding: 'utf8'});
  if (compiled.status !== 0 || quoted.status !== 0 || quoted.stdout !== remote) throw new Error('Remote script or SSH quoting validation failed.');
  console.log('Remote script syntax and SSH quoting validated.');
  process.exit(0);
}
const source = parseEnv(readFileSync(options['env-file'] || new URL('../backend/.env', import.meta.url), 'utf8'));
const settings = Object.fromEntries(Object.entries(source).filter(([key, value]) => /^(GEMINI_|AI_)/.test(key) && value !== ''));
if (!settings.GEMINI_API_KEY) throw new Error('GEMINI_API_KEY is missing from the local environment file.');
if (options['with-github']) {
  if (!source.GITHUB_APP_ID || !source.GITHUB_APP_PRIVATE_KEY) throw new Error('GitHub App ID and private key are required.');
  const key = createPrivateKey(source.GITHUB_APP_PRIVATE_KEY.replaceAll('\\n', '\n'));
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url');
  const now = Math.floor(Date.now() / 1000);
  const unsigned = encode({alg: 'RS256', typ: 'JWT'}) + '.' + encode({iat: now - 60, exp: now + 540, iss: source.GITHUB_APP_ID});
  const jwt = unsigned + '.' + sign('RSA-SHA256', Buffer.from(unsigned), key).toString('base64url');
  const response = await fetch('https://api.github.com/app', {headers: {Authorization: 'Bearer ' + jwt, Accept: 'application/vnd.github+json', 'User-Agent': 'GitLapse-production-configuration'}});
  if (!response.ok) throw new Error('GitHub App authentication failed: HTTP ' + response.status);
  const app = await response.json();
  if (String(app.id) !== source.GITHUB_APP_ID) throw new Error('GitHub App ID does not match its private key.');
  Object.assign(settings, {GITHUB_APP_ID: String(app.id), GITHUB_APP_PRIVATE_KEY: source.GITHUB_APP_PRIVATE_KEY.replaceAll('\\n', '\n'), GITHUB_APP_SLUG: app.slug});
  // Preserve the VM's generated production webhook secret; configure GitHub to match it.
}
// Credentials travel only over encrypted SSH stdin, never in command arguments or logs.
const result = spawnSync('ssh', ['-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes', 'ubuntu@168.138.91.25', 'sudo python3 -c ' + shellQuote(remote)], {input: JSON.stringify(settings), encoding: 'utf8', timeout: 180000, maxBuffer: 1024 * 1024});
if (result.error) throw new Error('SSH configuration failed: ' + result.error.message);
process.stdout.write(result.stdout || '');
process.stderr.write(result.stderr || '');
process.exitCode = result.status ?? 1;
